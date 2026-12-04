(ns metabase.http-request.core
  (:require
   [metabase.http-request.db :as http-request.db]
   [metabase.http-request.mask]
   [metabase.http-request.render]
   [metabase.http-request.response]
   [metabase.http-request.schema :as http-request.schema]
   [metabase.http-request.send]
   [metabase.http-request.settings]
   [metabase.premium-features.core :refer [defenterprise-schema]]
   [metabase.util.i18n :refer [tru]]
   [metabase.util.malli :as mu]
   [potemkin :as p]))

(p/import-vars
 [metabase.http-request.mask
  mask]
 [metabase.http-request.render
  config-value-error
  fill-config
  graphql-writes?
  host-placeholders-ok?
  literal-text
  path-parameter-names
  render-request
  request-template-errors
  template-names]
 [metabase.http-request.response
  effective-response
  map-response
  max-retry-after-seconds]
 [metabase.http-request.send
  allowed-origin?
  check-secret-origins!
  origin
  origin-string
  request-headers
  send!]
 [metabase.http-request.settings
  http-request-allowed-networks
  http-request-identity-allowed-origins])

(defn- no-jwt-message []
  (tru "Sending the user''s identity requires JWT authentication, which this instance doesn''t have."))

(defenterprise-schema sign-identity :- :string
  "A JWT for the `X-Metabase-Identity` header of a request: who `user` is, bound to the request's method, URL and
  origin, the data app and action that send it, and the request id, valid for 60 seconds and signed with the JWT SSO
  shared secret. It carries a marker claim that JWT login refuses, since the same secret verifies logins.

  Throws a 400 `not-configured` without JWT authentication, when the shared secret isn't set, or when the URL's origin
  isn't among `http-request-identity-allowed-origins`."
  metabase-enterprise.sso.http-identity
  [_identity-request :- ::http-request.schema/identity-request]
  (throw (ex-info (no-jwt-message) {:status-code 400 :error-code "not-configured"})))

(defenterprise-schema identity-setup-errors :- [:sequential :string]
  "What keeps this instance from signing a user's identity for any request, as [[sign-identity]] would say it: no JWT
  authentication, no JWT shared secret, or no origin allowed to receive identity. Empty when nothing does; whether a
  request's own origin is allowed is for [[sign-identity]] to check."
  metabase-enterprise.sso.http-identity
  []
  [(no-jwt-message)])

(defmulti usages
  "The names of the secrets and env values that `consumer`, the keyword of a module whose items send HTTP requests,
  uses, each with the items that use it: `{:secrets {name [{:id :name}]} :env {name [{:id :name :default?}]}}`, an env
  item's `:default` being what it falls back to while the env value isn't set. Each consumer implements it for its own
  keyword; nothing stores the references, so a name may be used and not set."
  {:arglists '([consumer])}
  identity)

(defn all-usages
  "What every consumer of [[usages]] answers, merged: each name with the items of every consumer that use it."
  []
  (transduce (map usages)
             (partial merge-with (partial merge-with into))
             {}
             (keys (methods usages))))

(def ^:private Names
  [:or [:set :string] [:sequential :string]])

(mu/defn secret-values :- [:map-of :string [:map {:closed true}
                                            [:value         :string]
                                            [:allowed_hosts [:sequential :string]]]]
  "The value and allowed hosts of each secret named exactly one of `names`, by name. Only the sender of HTTP requests
  reads them."
  [names :- Names]
  (let [names (set names)]
    (into {}
          (keep (fn [{secret-name :name :keys [value allowed_hosts]}]
                  (when (names secret-name)
                    [secret-name {:value value :allowed_hosts allowed_hosts}])))
          (http-request.db/secrets-with-values (vec names)))))

(mu/defn set-names :- [:map {:closed true}
                       [:secrets [:set :string]]
                       [:env     [:set :string]]]
  "Which of `names`, the names of secrets and env values as `{:secrets names :env names}`, this instance has set, in
  the same shape, matching names exactly. Reads no value, and runs one statement for each kind it is given names of."
  [{:keys [secrets env]} :- [:map {:closed true}
                             [:secrets {:optional true} Names]
                             [:env     {:optional true} Names]]]
  (let [stored (fn [names select-names]
                 (let [names (set names)]
                   (if (seq names)
                     (into #{} (filter names) (select-names (vec names)))
                     #{})))]
    {:secrets (stored secrets http-request.db/secret-names)
     :env     (stored env http-request.db/env-names)}))

(mu/defn env-values :- [:map-of :string :string]
  "The value of each env value named exactly one of `names`, by name."
  [names :- Names]
  (let [names (set names)]
    (into {}
          (keep (fn [{env-name :name :keys [value]}]
                  (when (names env-name)
                    [env-name value])))
          (http-request.db/envs-with-values (vec names)))))
