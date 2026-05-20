(ns nexus.core
  "Entry point. Starts the nREPL server and the MCP stdio loop.
   Registers the initial built-in tool set before either server starts.

   Run with:
     clojure -M:run          (deps.edn :run alias)
     clojure -M -m nexus.core

   The MCP stdio loop blocks the main thread. The nREPL server runs in
   background daemon threads managed by nREPL itself."
  (:require [nexus.mcp         :as mcp]
            [nexus.repl        :as repl]
            [nexus.self-modify :as self-modify]
            [nexus.tools       :as tools])
  (:gen-class))

;;; ---------------------------------------------------------------------------
;;; Initial built-in tools
;;; ---------------------------------------------------------------------------

(defn- register-initial-tools!
  "Register the harness's five built-in tools. Called once at startup.
   These are the meta-tools that make the harness self-modifying."
  []

  ;; list_tools — introspect the live registry
  (tools/register-tool!
   "list_tools"
   "Return the current tool registry: names, descriptions, versions. No args required."
   (fn [_args]
     (into {}
           (map (fn [[k v]] [k (dissoc v :handler)])
                @tools/tools))))

  ;; modify_tool — hot-swap a tool's handler
  (tools/register-tool!
   "modify_tool"
   (str "Replace a tool's implementation at runtime without restart. "
        "Args: {:tool-name str :source str} "
        "where source is a Clojure fn literal, e.g. "
        "\"(fn [{:keys [query]}] (str \\\"result: \\\" query))\". "
        "Returns {:modified name :version n}.")
   (fn [{:keys [tool-name source]}]
     (self-modify/modify-tool! tool-name source)))

  ;; inspect — inspect any var or namespace in the live system
  (tools/register-tool!
   "inspect"
   (str "Inspect a var or namespace in the running JVM. "
        "Args: {:target str} where target is a fully-qualified var "
        "(e.g. 'nexus.tools/tools') or a namespace (e.g. 'nexus.tools'). "
        "Returns metadata and type information.")
   (fn [{:keys [target]}]
     (try
       (let [sym (symbol target)]
         (cond
           ;; Resolved as a Var
           (resolve sym)
           (let [v (resolve sym)]
             {:var    (str v)
              :type   (str (type @v))
              :meta   (into {} (map (fn [[k val]] [(str k) (str val)]) (meta v)))})

           ;; Resolved as a Namespace
           (find-ns sym)
           {:namespace (str sym)
            :publics   (sort (map str (keys (ns-publics (find-ns sym)))))}

           :else
           {:error (str "Cannot resolve: " target)}))
       (catch Exception e
         {:error (.getMessage e)}))))

  ;; eval_form — escape hatch for arbitrary Clojure
  (tools/register-tool!
   "eval_form"
   (str "Evaluate arbitrary Clojure at runtime. Full system access — use carefully. "
        "Args: {:form str} where form is any valid Clojure expression. "
        "Returns {:result str} or {:error str}.")
   (fn [{:keys [form]}]
     (try
       {:result (str (eval (read-string form)))}
       (catch Exception e
         {:error (.getMessage e)}))))

  ;; reload_ns — reload a namespace from disk
  (tools/register-tool!
   "reload_ns"
   (str "Reload a Clojure namespace from its source file on disk. "
        "Args: {:ns-name str}, e.g. {:ns-name \"nexus.tools\"}. "
        "Picks up source changes without restarting the process.")
   (fn [{:keys [ns-name]}]
     (try
       (require (symbol ns-name) :reload)
       {:reloaded ns-name}
       (catch Exception e
         {:error (.getMessage e)})))))

;;; ---------------------------------------------------------------------------
;;; Entry point
;;; ---------------------------------------------------------------------------

(defn -main [& _args]
  (binding [*out* *err*]
    (println "[nexus] Starting harness..."))

  ;; Register tools before starting servers so both servers see them.
  (register-initial-tools!)

  (binding [*out* *err*]
    (println (str "[nexus] Registered " (count @tools/tools) " initial tools: "
                  (vec (keys @tools/tools)))))

  ;; nREPL server runs in background daemon threads.
  (repl/start-server! 7888)

  ;; MCP stdio loop blocks the main thread until stdin closes.
  (mcp/start-stdio-loop!))
