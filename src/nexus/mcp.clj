(ns nexus.mcp
  "MCP (Model Context Protocol) server over stdio.

   Wire format: newline-delimited JSON-RPC 2.0.
   Each message is one JSON object followed by \\n.
   Reads from System/in, writes to System/out.
   ALL non-protocol output (logs, errors) goes to *err* / System/err.

   Supported methods:
     initialize            — handshake, returns server capabilities
     notifications/initialized — client ready signal (no response)
     tools/list            — enumerate all registered tools
     tools/call            — invoke a tool by name
     ping                  — liveness check"
  (:require [cheshire.core :as json]
            [clojure.walk  :as walk]
            [nexus.tools   :as tools])
  (:import [java.io BufferedReader InputStreamReader]))

;;; ---------------------------------------------------------------------------
;;; JSON-RPC response builders
;;; ---------------------------------------------------------------------------

(defn- ok
  "Build a JSON-RPC 2.0 success response."
  [id result]
  {"jsonrpc" "2.0" "id" id "result" result})

(defn- err
  "Build a JSON-RPC 2.0 error response."
  [id code message]
  {"jsonrpc" "2.0" "id" id "error" {"code" code "message" message}})

;;; ---------------------------------------------------------------------------
;;; Tool schema helpers
;;; ---------------------------------------------------------------------------

(defn- tool->mcp-def
  "Convert an internal tool registry entry to an MCP tool definition.
   Uses a permissive inputSchema since the registry has no formal param schemas."
  [[name {:keys [description]}]]
  {"name"        name
   "description" description
   "inputSchema" {"type"                 "object"
                  "additionalProperties" true}})

(defn- result->content
  "Wrap a tool result in MCP content format (array of content items)."
  [result]
  [{"type" "text"
    "text" (if (string? result)
             result
             (json/generate-string result))}])

;;; ---------------------------------------------------------------------------
;;; Method dispatch
;;; ---------------------------------------------------------------------------

(defmulti ^:private handle
  "Dispatch a JSON-RPC request to the appropriate handler.
   Dispatches on the method string. Returns a response map, or nil for
   notifications (requests with no id that need no reply)."
  (fn [_id method _params] method))

(defmethod handle "initialize"
  [id _method _params]
  (ok id {"protocolVersion" "2024-11-05"
           "capabilities"    {"tools" {}}
           "serverInfo"      {"name" "nexus" "version" "0.1.0"}}))

(defmethod handle "notifications/initialized"
  [_id _method _params]
  nil) ; notification — no response

(defmethod handle "tools/list"
  [id _method _params]
  (ok id {"tools" (mapv tool->mcp-def @tools/tools)}))

(defmethod handle "tools/call"
  [id _method params]
  (let [tool-name (get params "name")
        raw-args  (get params "arguments" {})]
    (if-not tool-name
      (err id -32602 "Missing required parameter: 'name'")
      (let [args   (walk/keywordize-keys raw-args)
            result (tools/call-tool tool-name args)]
        (if-let [error-msg (:error result)]
          (err id -32000 error-msg)
          (ok id {"content" (result->content result)}))))))

(defmethod handle "ping"
  [id _method _params]
  (ok id {}))

(defmethod handle :default
  [id method _params]
  ;; Only send error for requests (have id). Notifications (nil id) are silently ignored.
  (when id
    (err id -32601 (str "Method not found: " method))))

;;; ---------------------------------------------------------------------------
;;; Stdio transport
;;; ---------------------------------------------------------------------------

(defn- send!
  "Serialize response to JSON and write to stdout followed by newline + flush."
  [response]
  (when response
    (println (json/generate-string response))
    (flush)))

(defn- dispatch
  "Parse and dispatch one raw JSON line. Returns the response map or nil."
  [line]
  (try
    (let [msg    (json/parse-string line)
          id     (get msg "id")
          method (get msg "method")
          params (get msg "params" {})]
      ;; notifications have no "id" key at all — use contains? not nil?
      (if (contains? msg "id")
        (handle id method params)
        (handle nil method params)))
    (catch Exception e
      (binding [*out* *err*]
        (println "[nexus/mcp] parse error:" (.getMessage e)))
      (err nil -32700 "Parse error"))))

(defn start-stdio-loop!
  "Block the current thread reading JSON-RPC messages from stdin.
   This is the main loop — it exits only when stdin is closed (EOF).
   Logs go to stderr; JSON responses go to stdout."
  []
  (binding [*out* *err*]
    (println "[nexus] MCP stdio server ready"))
  (let [reader (BufferedReader. (InputStreamReader. System/in))]
    (loop [line (.readLine reader)]
      (when line
        (-> line dispatch send!)
        (recur (.readLine reader)))))
  (binding [*out* *err*]
    (println "[nexus] MCP stdio server stopped (stdin closed)")))
