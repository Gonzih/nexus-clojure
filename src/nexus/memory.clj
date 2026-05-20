(ns nexus.memory
  "Session-persistent key-value memory store.

   A global atom separate from the tool registry. Survives tool hot-swaps
   (because it lives in its own namespace with defonce) but does not survive
   process restarts (Phase 3 disk persistence is tracked in DESIGN.md).

   Security note: memory is a prompt-injection persistence surface.
   Every entry is timestamped so the agent can inspect staleness.
   The governance middleware in nexus.repl can be extended to protect keys.")

;;; ---------------------------------------------------------------------------
;;; State
;;; ---------------------------------------------------------------------------

;; Memory store: {key → {:value any :updated-at epoch-ms}}
(defonce memory (atom {}))

;;; ---------------------------------------------------------------------------
;;; Operations
;;; ---------------------------------------------------------------------------

(defn remember!
  "Store a value under key. Overwrites any existing value.
   Returns {:remembered key :value val}."
  [k v]
  (swap! memory assoc k {:value v :updated-at (System/currentTimeMillis)})
  {:remembered k :value v})

(defn recall
  "Return the stored entry for key, or nil if absent.
   Returns {:value any :updated-at epoch-ms} or nil."
  [k]
  (get @memory k))

(defn forget!
  "Delete a key from memory.
   Returns {:forgotten key} or {:error str} if key did not exist."
  [k]
  (if (contains? @memory k)
    (do (swap! memory dissoc k)
        {:forgotten k})
    {:error (str "No memory entry for key: " k)}))

(defn recall-all
  "Return a snapshot of all stored entries.
   Returns {key → {:value any :updated-at epoch-ms}}."
  []
  @memory)
