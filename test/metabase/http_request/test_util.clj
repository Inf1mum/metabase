(ns metabase.http-request.test-util
  (:require
   [ring.adapter.jetty :as jetty])
  (:import
   (org.eclipse.jetty.server Server)))

(set! *warn-on-reflection* true)

(defn do-with-server
  "Calls `f` with the base URL of a local server that answers with `handler`, and an atom of the requests it got."
  [handler f]
  (let [requests       (atom [])
        ^Server server (jetty/run-jetty (fn [req]
                                          (swap! requests conj (update req :body slurp))
                                          (handler req))
                                        {:port 0 :join? false})]
    (try
      (f (str "http://localhost:" (.. server getURI getPort)) requests)
      (finally
        (.stop server)))))
