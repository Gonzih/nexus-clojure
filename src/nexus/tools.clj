(ns nexus.tools)

;;; ---------------------------------------------------------------------------
;;; State — defonce so atoms survive (require :reload)
;;; ---------------------------------------------------------------------------

(defonce tools
  "The live tool registry.
   Shape: {tool-name → {:description str
                        :handler     (fn [args] result)
                        :version     int          ; bumped on each modify-tool!
                        :source      str-or-nil}} ; last source string, for rollback"
  (atom {}))

(defonce modification-log
  "Append-only log of every tool modification.
   Shape: [{:tool str :source str :version int :ts long}]"
  (atom []))

;;; ---------------------------------------------------------------------------
;;; Registry operations
;;; ---------------------------------------------------------------------------

(defn register-tool!
  "Register (or replace) a tool in the registry.
   Does not touch modification-log — use self-modify/modify-tool! for
   versioned, logged replacements."
  [name description handler]
  (swap! tools assoc name {:description description
                           :handler     handler
                           :version     0
                           :source      nil}))

(defn call-tool
  "Invoke a registered tool by name with an args map.
   Returns the tool's return value, or {:error str} on failure."
  [name args]
  (if-let [tool (get @tools name)]
    (try
      ((:handler tool) args)
      (catch Exception e
        {:error (str "Tool execution failed: " (.getMessage e))}))
    {:error (str "Unknown tool: " name)}))
