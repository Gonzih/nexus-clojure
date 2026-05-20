(ns nexus.repl
  "nREPL server with a lightweight governance middleware.

   The governance middleware intercepts eval ops and blocks:
     - System/exit and Runtime/halt (process termination)
     - remove-ns (namespace destruction)
   All other forms pass through to the standard nREPL eval handler.

   The nREPL server is the human-facing interface: connect any nREPL
   client (CIDER, Calva, rebel-readline) to port 7888 to inspect or
   extend the running harness interactively."
  (:require [nrepl.middleware :as middleware]
            [nrepl.misc       :refer [response-for]]
            [nrepl.server     :as    server]
            [nrepl.transport  :as    transport]))

;;; ---------------------------------------------------------------------------
;;; Governance: forms blocked from eval
;;; ---------------------------------------------------------------------------

(def ^:private blocked-top-forms
  "Symbols whose appearance as the head of a top-level form are rejected."
  #{"System/exit" "Runtime/halt" "remove-ns"})

(defn- read-form
  "Safely read a code string into a Clojure form. Returns nil on parse error."
  [code]
  (when (seq code)
    (try (read-string code)
         (catch Exception _ nil))))

(defn- blocked?
  "Returns true if the top-level form is on the blocked list."
  [form]
  (and (seq? form)
       (contains? blocked-top-forms (str (first form)))))

;;; ---------------------------------------------------------------------------
;;; nREPL middleware
;;; ---------------------------------------------------------------------------

(defn governance-middleware
  "Wraps the nREPL eval handler. Rejects blocked operations before they reach eval."
  [handler]
  (fn [{:keys [op code transport] :as msg}]
    (if (= op "eval")
      (let [form (read-form code)]
        (if (blocked? form)
          (transport/send
           transport
           (response-for msg
                         :status #{"error" "done"}
                         :err (str "Governance: disallowed operation — "
                                   (first form) "\n")))
          (handler msg)))
      (handler msg))))

;; Descriptor tells nREPL's middleware ordering system about this middleware.
;; :expects #{"eval"} means it must sit above (wrap) the eval handler.
(middleware/set-descriptor!
 #'governance-middleware
 {:requires #{}
  :expects  #{"eval"}
  :handles  {}})

;;; ---------------------------------------------------------------------------
;;; Server lifecycle
;;; ---------------------------------------------------------------------------

(defonce ^:private server-ref (atom nil))

(defn start-server!
  "Start the nREPL server on port. Returns the server object.
   Logs to stderr so it doesn't contaminate the MCP stdio channel."
  [port]
  (let [srv (server/start-server
             :port    port
             :handler (server/default-handler #'governance-middleware))]
    (reset! server-ref srv)
    (binding [*out* *err*]
      (println (str "[nexus] nREPL server listening on port " port)))
    srv))

(defn stop-server!
  "Stop the running nREPL server."
  []
  (when-let [srv @server-ref]
    (server/stop-server srv)
    (reset! server-ref nil)
    (binding [*out* *err*]
      (println "[nexus] nREPL server stopped"))))
