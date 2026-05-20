(ns nexus.self-modify
  "Self-modification primitives. These are the harness's ability to
   rewrite itself at runtime — the core innovation.

   All modifications go through modify-tool! which:
   1. Evals the new source (read-string → eval)
   2. Atomically replaces the handler in the tools atom
   3. Appends a versioned entry to the modification-log for rollback

   The source string must be a Clojure fn literal, e.g.:
     \"(fn [{:keys [query]}] (str \\\"result: \\\" query))\""
  (:require [nexus.tools :as tools]))

;;; ---------------------------------------------------------------------------
;;; Core: modify an existing tool
;;; ---------------------------------------------------------------------------

(defn modify-tool!
  "Replace a running tool's handler with new code.
   new-source must eval to a fn, e.g. '(fn [args] ...)'.
   Returns {:modified tool-name :version n} or {:error str}."
  [tool-name new-source]
  (if-not (get @tools/tools tool-name)
    {:error (str "Unknown tool: " tool-name)}
    (try
      (let [new-fn          (eval (read-string new-source))
            current-version (get-in @tools/tools [tool-name :version] 0)
            new-version     (inc current-version)]
        (swap! tools/tools update tool-name
               (fn [tool]
                 (assoc tool
                        :handler new-fn
                        :version new-version
                        :source  new-source)))
        (swap! tools/modification-log conj
               {:tool    tool-name
                :source  new-source
                :version new-version
                :ts      (System/currentTimeMillis)})
        {:modified tool-name :version new-version})
      (catch Exception e
        {:error (str "modify-tool! failed: " (.getMessage e))}))))

;;; ---------------------------------------------------------------------------
;;; Add a brand-new tool at runtime
;;; ---------------------------------------------------------------------------

(defn add-tool!
  "Register a completely new tool at runtime.
   source must eval to a fn.
   Returns {:added tool-name} or {:error str}."
  [tool-name description source]
  (try
    (let [new-fn (eval (read-string source))]
      (tools/register-tool! tool-name description new-fn)
      ;; Store source so it's available for inspection/rollback
      (swap! tools/tools update tool-name assoc :source source)
      {:added tool-name})
    (catch Exception e
      {:error (str "add-tool! failed: " (.getMessage e))})))

;;; ---------------------------------------------------------------------------
;;; Inspect a tool's current metadata (without the live fn)
;;; ---------------------------------------------------------------------------

(defn inspect-tool
  "Return the current metadata for a tool, excluding the live handler fn
   (which is not serialisable).
   Returns {:description :version :source} or {:error str}."
  [tool-name]
  (if-let [tool (get @tools/tools tool-name)]
    (dissoc tool :handler)
    {:error (str "Unknown tool: " tool-name)}))

;;; ---------------------------------------------------------------------------
;;; Rollback to a previous version
;;; ---------------------------------------------------------------------------

(defn rollback-tool!
  "Revert a tool to a previously logged version.
   Finds the entry in modification-log with matching tool-name and version,
   re-evals its source, and replaces the live handler.
   Returns {:rolled-back tool-name :to-version version} or {:error str}."
  [tool-name version]
  (let [target (->> @tools/modification-log
                    (filter #(and (= tool-name (:tool %))
                                  (= version (:version %))))
                    first)]
    (if-not target
      {:error (str "No version " version " found for tool " tool-name)}
      (try
        (let [new-fn (eval (read-string (:source target)))]
          (swap! tools/tools update tool-name assoc :handler new-fn :version version)
          {:rolled-back tool-name :to-version version})
        (catch Exception e
          {:error (str "rollback-tool! failed: " (.getMessage e))})))))

;;; ---------------------------------------------------------------------------
;;; Modification history for a specific tool
;;; ---------------------------------------------------------------------------

(defn tool-history
  "Return all modification-log entries for a given tool, newest first."
  [tool-name]
  (->> @tools/modification-log
       (filter #(= tool-name (:tool %)))
       (sort-by :version >)
       (map #(dissoc % :source)))) ; omit large source strings from summary
