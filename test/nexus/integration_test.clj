(ns nexus.integration-test
  "Integration tests: register built-in tools, call them via the tool registry,
   and exercise the full self-improvement loop.
   Also verifies nREPL starts cleanly on a free port."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [nexus.tools       :as tools]
            [nexus.self-modify :as sm]
            [nexus.memory      :as memory]
            [nexus.planning    :as planning]
            [nexus.repl        :as repl]
            ;; ensure core ns is loaded so register-initial-tools! is defined
            [nexus.core]))

;;; ---------------------------------------------------------------------------
;;; Helpers
;;; ---------------------------------------------------------------------------

(defn- find-free-port
  "Ask the OS for a free TCP port number."
  []
  (let [ss   (java.net.ServerSocket. 0)
        port (.getLocalPort ss)]
    (.close ss)
    port))

;;; ---------------------------------------------------------------------------
;;; Suite-level fixture: start fresh atoms + nREPL, tear down after all tests
;;; ---------------------------------------------------------------------------

(def ^:dynamic *nrepl-server* nil)

(defn suite-fixture [f]
  ;; Reset shared atom state
  (reset! tools/tools {})
  (reset! tools/modification-log [])
  (reset! memory/memory {})
  (reset! planning/plans {})
  ;; Register the built-in tools exactly as core.clj does at startup
  (#'nexus.core/register-initial-tools!)
  ;; Start nREPL on a free port; bind it for potential teardown
  (let [port   (find-free-port)
        server (repl/start-server! port)]
    (binding [*nrepl-server* server]
      (try
        (f)
        (finally
          (repl/stop-server!))))))

(use-fixtures :once suite-fixture)

;;; ---------------------------------------------------------------------------
;;; Built-in tool: list_tools
;;; ---------------------------------------------------------------------------

(deftest list-tools-returns-registry-snapshot
  (let [result (tools/call-tool "list_tools" {})]
    (testing "returns a map"
      (is (map? result)))
    (testing "all original built-in tools are listed"
      (doseq [n ["list_tools" "modify_tool" "inspect" "eval_form" "reload_ns"]]
        (is (contains? result n) (str "missing: " n))))
    (testing "new built-in tools are listed"
      (doseq [n ["rollback_tool" "score_tool" "remember" "recall" "forget"
                 "create_plan" "update_step" "get_plan"]]
        (is (contains? result n) (str "missing: " n))))))

;;; ---------------------------------------------------------------------------
;;; Built-in tool: inspect
;;; ---------------------------------------------------------------------------

(deftest inspect-resolves-var
  (let [result (tools/call-tool "inspect" {:target "nexus.tools/tools"})]
    (testing "no error"
      (is (not (contains? result :error))))
    (testing "returns :var key"
      (is (contains? result :var)))))

(deftest inspect-resolves-namespace
  (let [result (tools/call-tool "inspect" {:target "nexus.tools"})]
    (testing "no error"
      (is (not (contains? result :error))))
    (testing "returns :publics key"
      (is (contains? result :publics)))))

(deftest inspect-unknown-target-returns-error
  (let [result (tools/call-tool "inspect" {:target "does.not/exist"})]
    (is (contains? result :error))))

;;; ---------------------------------------------------------------------------
;;; Built-in tool: eval_form
;;; ---------------------------------------------------------------------------

(deftest eval-form-evaluates-clojure-expression
  (let [result (tools/call-tool "eval_form" {:form "(+ 2 3)"})]
    (testing "no error"
      (is (not (contains? result :error))))
    (testing ":result is \"5\""
      (is (= "5" (:result result))))))

(deftest eval-form-bad-syntax-returns-error
  (let [result (tools/call-tool "eval_form" {:form "((((bad"})]
    (is (contains? result :error))))

;;; ---------------------------------------------------------------------------
;;; Built-in tool: reload_ns
;;; ---------------------------------------------------------------------------

(deftest reload-ns-reloads-known-namespace
  (let [result (tools/call-tool "reload_ns" {:ns-name "nexus.tools"})]
    (testing "no error"
      (is (not (contains? result :error))))
    (testing "returns :reloaded key"
      (is (= "nexus.tools" (:reloaded result))))))

(deftest reload-ns-unknown-namespace-returns-error
  (let [result (tools/call-tool "reload_ns" {:ns-name "no.such.ns"})]
    (is (contains? result :error))))

;;; ---------------------------------------------------------------------------
;;; Built-in tool: modify_tool (via tool registry dispatch)
;;; ---------------------------------------------------------------------------

(deftest modify-tool-via-tool-registry
  ;; Register a scratch tool so we don't disturb built-ins
  (tools/register-tool! "scratch" "scratch pad" (fn [_] "original"))
  (let [result (tools/call-tool "modify_tool"
                                {:tool-name "scratch"
                                 :source    "(fn [_] \"replaced\")"})]
    (testing "modify via tool registry returns :modified key"
      (is (contains? result :modified)))
    (testing "tool returns new result after modification"
      (is (= "replaced" (tools/call-tool "scratch" {}))))))

;;; ---------------------------------------------------------------------------
;;; Self-improvement loop: register → modify → call → confirm
;;; ---------------------------------------------------------------------------

(deftest self-improvement-loop
  ;; 1. Register a new tool at runtime
  (let [add-result (sm/add-tool!
                    "counter"
                    "Returns a fixed number"
                    "(fn [_] 1)")]
    (testing "add-tool! succeeds"
      (is (= {:added "counter"} add-result))))

  ;; 2. Call it — expect original behaviour
  (testing "original behaviour"
    (is (= 1 (tools/call-tool "counter" {}))))

  ;; 3. Modify it at runtime
  (let [mod-result (sm/modify-tool! "counter" "(fn [_] 99)")]
    (testing "modify-tool! returns :modified"
      (is (contains? mod-result :modified))))

  ;; 4. Call again — confirm new behaviour
  (testing "new behaviour after modification"
    (is (= 99 (tools/call-tool "counter" {}))))

  ;; 5. Version should be 1 (one modification after initial add at v0)
  (testing "version incremented"
    (is (= 1 (get-in @tools/tools ["counter" :version]))))

  ;; 6. Modification log captures the event
  (let [history (sm/tool-history "counter")]
    (testing "history has one entry"
      (is (= 1 (count history))))
    (testing "history entry has correct tool name"
      (is (= "counter" (:tool (first history)))))))

;;; ---------------------------------------------------------------------------
;;; Built-in tool: rollback_tool
;;; ---------------------------------------------------------------------------

(deftest rollback-tool-reverts-to-previous-version
  (tools/register-tool! "rev-tool" "reversible" (fn [_] "v0"))
  (sm/modify-tool! "rev-tool" "(fn [_] \"v1\")")
  (testing "after modify, tool returns v1"
    (is (= "v1" (tools/call-tool "rev-tool" {}))))
  (let [result (tools/call-tool "rollback_tool"
                                {:tool-name "rev-tool" :version 1})]
    (testing "rollback returns :rolled-back key"
      (is (contains? result :rolled-back)))
    (testing "tool returns v1 again after rollback to version 1"
      (is (= "v1" (tools/call-tool "rev-tool" {}))))))

(deftest rollback-tool-unknown-tool-returns-error
  (let [result (tools/call-tool "rollback_tool" {:tool-name "no-such" :version 1})]
    (is (contains? result :error))))

;;; ---------------------------------------------------------------------------
;;; Built-in tool: score_tool
;;; ---------------------------------------------------------------------------

(deftest score-tool-truthy-expression-scores-one
  (let [result (tools/call-tool "score_tool" {:test "(= 1 1)"})]
    (testing "no error"
      (is (not (contains? result :error))))
    (testing ":score is 1.0"
      (is (= 1.0 (:score result))))
    (testing ":passed is true"
      (is (true? (:passed result))))))

(deftest score-tool-falsy-expression-scores-zero
  (let [result (tools/call-tool "score_tool" {:test "(= 1 2)"})]
    (is (= 0.0 (:score result)))
    (is (false? (:passed result)))))

(deftest score-tool-numeric-expression-clamped
  (let [result (tools/call-tool "score_tool" {:test "0.75"})]
    (is (= 0.75 (:score result)))
    (is (true? (:passed result)))))

(deftest score-tool-exception-scores-zero
  (let [result (tools/call-tool "score_tool" {:test "(/ 1 0)"})]
    (is (= 0.0 (:score result)))
    (is (false? (:passed result)))
    (is (contains? result :error))))

;;; ---------------------------------------------------------------------------
;;; Built-in tools: remember / recall / forget
;;; ---------------------------------------------------------------------------

(deftest memory-round-trip-via-tools
  (let [rem-result (tools/call-tool "remember" {:key "greeting" :value "hello"})]
    (testing "remember returns :remembered"
      (is (= "greeting" (:remembered rem-result)))))
  (let [rec-result (tools/call-tool "recall" {:key "greeting"})]
    (testing "recall returns stored value"
      (is (= "hello" (:value rec-result)))))
  (let [forget-result (tools/call-tool "forget" {:key "greeting"})]
    (testing "forget returns :forgotten"
      (is (= "greeting" (:forgotten forget-result)))))
  (let [after-forget (tools/call-tool "recall" {:key "greeting"})]
    (testing "recall after forget returns :found false"
      (is (false? (:found after-forget))))))

;;; ---------------------------------------------------------------------------
;;; Built-in tools: create_plan / update_step / get_plan
;;; ---------------------------------------------------------------------------

(deftest plan-round-trip-via-tools
  (let [steps   [{:id "s1" :description "first step"}
                 {:id "s2" :description "second step" :depends-on ["s1"]}]
        created (tools/call-tool "create_plan" {:goal "test goal" :steps steps})]
    (testing "create_plan returns :id"
      (is (string? (:id created))))

    (let [plan-id (:id created)]
      (let [updated (tools/call-tool "update_step"
                                     {:plan-id plan-id :step-id "s1" :status "done"})]
        (testing "update_step returns updated plan"
          (is (not (contains? updated :error)))))

      (let [fetched (tools/call-tool "get_plan" {:plan-id plan-id})]
        (testing "get_plan retrieves stored plan"
          (is (= "test goal" (:goal fetched))))))))
