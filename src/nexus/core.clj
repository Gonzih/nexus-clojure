(ns nexus.core
  "Entry point. Starts the nREPL server and the MCP stdio loop.
   Registers the initial built-in tool set before either server starts.

   Run with:
     clojure -M:run          (deps.edn :run alias)
     clojure -M -m nexus.core

   The MCP stdio loop blocks the main thread. The nREPL server runs in
   background daemon threads managed by nREPL itself."
  (:require [nexus.mcp         :as mcp]
            [nexus.memory      :as memory]
            [nexus.planning    :as planning]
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
         {:error (.getMessage e)}))))

  ;; rollback_tool — revert a tool to a previous version
  (tools/register-tool!
   "rollback_tool"
   (str "Revert a tool to a previously logged version. "
        "Args: {:tool-name str :version int}. "
        "Finds the version in modification-log, re-evals its source, and restores the handler. "
        "Returns {:rolled-back name :to-version n} or {:error str}.")
   (fn [{:keys [tool-name version]}]
     (self-modify/rollback-tool! tool-name version)))

  ;; score_tool — evaluate a test expression and return a score (locked-oracle pattern)
  (tools/register-tool!
   "score_tool"
   (str "Evaluate a test expression and return a numeric score (0.0–1.0). "
        "Args: {:test str} where test is any Clojure expression. "
        "Score rules: truthy non-number → 1.0; falsy → 0.0; "
        "number → clamped to [0.0, 1.0]; exception → 0.0. "
        "Use this as the locked oracle in a modify → score → keep/rollback loop.")
   (fn [{:keys [test]}]
     (try
       (let [result (eval (read-string test))]
         (cond
           (number? result)
           {:score  (double (max 0.0 (min 1.0 (double result))))
            :result (str result)
            :passed (>= (double result) 0.5)}

           result
           {:score 1.0 :result (str result) :passed true}

           :else
           {:score 0.0 :result (str result) :passed false}))
       (catch Exception e
         {:score 0.0 :result nil :error (.getMessage e) :passed false}))))

  ;; remember — store a value in the persistent memory atom
  (tools/register-tool!
   "remember"
   (str "Store a value in the session-persistent memory store. "
        "Args: {:key str :value any}. "
        "The memory atom is separate from the tool registry and survives tool hot-swaps. "
        "Returns {:remembered key :value val}.")
   (fn [{:keys [key value]}]
     (memory/remember! key value)))

  ;; recall — retrieve a value from memory
  (tools/register-tool!
   "recall"
   (str "Retrieve a stored memory entry. "
        "Args: {:key str}. Returns {:value any :updated-at epoch-ms} or nil if absent. "
        "Use with no :key arg (pass {} or {:key nil}) to list all stored entries.")
   (fn [{:keys [key]}]
     (if key
       (or (memory/recall key)
           {:value nil :found false})
       (memory/recall-all))))

  ;; forget — delete a memory entry
  (tools/register-tool!
   "forget"
   (str "Delete a key from the memory store. "
        "Args: {:key str}. "
        "Returns {:forgotten key} or {:error str} if the key did not exist.")
   (fn [{:keys [key]}]
     (memory/forget! key)))

  ;; create_plan — store a structured task decomposition
  (tools/register-tool!
   "create_plan"
   (str "Store a structured execution plan as harness-native data. "
        "Args: {:goal str :steps [{:id str :description str :depends-on [str]}]}. "
        ":depends-on is optional (defaults to []). "
        "Returns the full plan map with :plan-id, or {:error str}.")
   (fn [{:keys [goal steps]}]
     (planning/create-plan! goal steps)))

  ;; update_step — update the status of a step within a plan
  (tools/register-tool!
   "update_step"
   (str "Update the status of a plan step. "
        "Args: {:plan-id str :step-id str :status str}. "
        "Valid statuses: pending, in-progress, done, failed. "
        "Returns the updated plan or {:error str}.")
   (fn [{:keys [plan-id step-id status]}]
     (planning/update-step! plan-id step-id (keyword status))))

  ;; get_plan — retrieve a stored plan
  (tools/register-tool!
   "get_plan"
   (str "Retrieve a stored plan by ID, or list all plans if no :plan-id given. "
        "Args: {:plan-id str} or {} to list all. "
        "Returns the plan map or a list of summaries.")
   (fn [{:keys [plan-id]}]
     (if plan-id
       (planning/get-plan plan-id)
       (planning/list-plans)))))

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
