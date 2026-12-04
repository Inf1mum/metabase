(ns metabase.http-request.init
  "Load the namespaces that register things as a side effect on system launch."
  (:require
   [metabase.http-request.models.env]
   [metabase.http-request.models.secret]
   [metabase.http-request.settings]))
