(ns nexus.integration-test
  "Integration tests: register built-in tools, call them via the tool registry,
   and exercise the full self-improvement loop.
   Also verifies nREPL starts cleanly on a free port."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [nexus.tools       :as tools]
            [nexus.self-modify :as sm]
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
    (testing "all five built-in tools are listed"
      (doseq [name ["list_tools" "modify_tool" "inspect" "eval_form" "reload_ns"]]
        (is (contains? result name) (str "missing: " name))))))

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
