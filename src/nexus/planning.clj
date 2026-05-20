(ns nexus.planning
  "Harness-native task decomposition.

   Stores structured plans as data — goal + list of steps with dependency edges.
   The LLM agent calls create_plan with a decomposition it has already generated;
   the harness stores it in a well-defined schema and makes it queryable.

   Plans survive tool hot-swaps (defonce) but not process restarts.

   Step statuses: :pending :in-progress :done :failed")

;;; ---------------------------------------------------------------------------
;;; State
;;; ---------------------------------------------------------------------------

;; Plans: {plan-id → {:id str :goal str :steps [step-map] :created-at epoch-ms}}
;; step-map: {:id str :description str :depends-on [str] :status keyword}
(defonce plans (atom {}))

;;; ---------------------------------------------------------------------------
;;; Private helpers
;;; ---------------------------------------------------------------------------

(defonce ^:private id-counter (atom 0))

(defn- gen-id
  "Generate a unique ID string using a monotonic counter + timestamp."
  [prefix]
  (str prefix "-" (swap! id-counter inc) "-" (System/currentTimeMillis)))

(defn- valid-step?
  "Returns true if step-map has required :id and :description fields."
  [step]
  (and (map? step)
       (string? (:id step))
       (string? (:description step))))

;;; ---------------------------------------------------------------------------
;;; Operations
;;; ---------------------------------------------------------------------------

(defn create-plan!
  "Create and store a new plan.
   goal     — string describing the overall objective
   steps    — sequence of maps, each with:
                :id          (string, unique within this plan)
                :description (string)
                :depends-on  (optional vector of :id strings — defaults to [])
   Returns {:plan-id str :goal str :steps [...]  :created-at epoch-ms}
   or {:error str} if input is invalid."
  [goal steps]
  (cond
    (not (string? goal))
    {:error "goal must be a string"}

    (not (sequential? steps))
    {:error "steps must be a sequence"}

    (not (every? valid-step? steps))
    {:error "each step must have a string :id and :description"}

    :else
    (let [plan-id   (gen-id "plan")
          now       (System/currentTimeMillis)
          norm-steps (mapv (fn [s]
                             (-> s
                                 (update :depends-on #(or % []))
                                 (assoc  :status :pending)))
                           steps)
          plan       {:id         plan-id
                      :goal       goal
                      :steps      norm-steps
                      :created-at now}]
      (swap! plans assoc plan-id plan)
      plan)))

(defn update-step!
  "Update the status of a step within a plan.
   plan-id — string, returned by create-plan!
   step-id — string matching one of the step :id values
   status  — keyword: :pending | :in-progress | :done | :failed
   Returns the updated plan or {:error str}."
  [plan-id step-id status]
  (let [allowed-statuses #{:pending :in-progress :done :failed}]
    (cond
      (not (contains? @plans plan-id))
      {:error (str "No plan found: " plan-id)}

      (not (contains? allowed-statuses status))
      {:error (str "Invalid status: " status ". Must be one of: " allowed-statuses)}

      :else
      (let [updated (swap! plans update-in [plan-id :steps]
                           (fn [steps]
                             (mapv (fn [s]
                                     (if (= step-id (:id s))
                                       (assoc s :status status)
                                       s))
                                   steps)))]
        (get updated plan-id)))))

(defn get-plan
  "Retrieve a plan by ID.
   Returns the plan map or {:error str} if not found."
  [plan-id]
  (or (get @plans plan-id)
      {:error (str "No plan found: " plan-id)}))

(defn list-plans
  "Return a summary of all stored plans (id + goal + step count).
   Omits step details for brevity."
  []
  (mapv (fn [[id p]]
          {:id         id
           :goal       (:goal p)
           :step-count (count (:steps p))
           :created-at (:created-at p)})
        @plans))
