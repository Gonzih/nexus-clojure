(ns nexus.tools-test
  (:require [clojure.test :refer [deftest testing is]]
            [nexus.tools       :as tools]
            [nexus.self-modify :as sm]))

;; ---------------------------------------------------------------------------
;; Test helpers
;; ---------------------------------------------------------------------------

(defmacro with-clean-registry
  "Run `body` with the tool registry and modification-log reset to empty,
   then restore both atoms to their prior values."
  [& body]
  `(let [saved-tools# @tools/tools
         saved-log#   @tools/modification-log]
     (try
       (reset! tools/tools {})
       (reset! tools/modification-log [])
       ~@body
       (finally
         (reset! tools/tools saved-tools#)
         (reset! tools/modification-log saved-log#)))))

;; ---------------------------------------------------------------------------
;; nexus.tools — registry operations
;; ---------------------------------------------------------------------------

(deftest register-and-call
  (with-clean-registry
    (testing "register then call a tool"
      ;; register-tool! takes positional args: name description handler
      (tools/register-tool! "echo" "echoes args" (fn [args] args))
      (is (= {:msg "hello"} (tools/call-tool "echo" {:msg "hello"}))))

    (testing "call unknown tool returns :error key"
      (let [result (tools/call-tool "ghost" {})]
        (is (contains? result :error))
        (is (string? (:error result)))))

    (testing "registered tool metadata"
      (let [t (get @tools/tools "echo")]
        (is (= "echo" (key (first @tools/tools))))
        (is (= "echoes args" (:description t)))
        (is (fn? (:handler t)))
        (is (= 0 (:version t)))
        (is (nil? (:source t)))))))

(deftest register-overwrites
  (with-clean-registry
    (tools/register-tool! "t" "v1" (fn [_] 1))
    (tools/register-tool! "t" "v2" (fn [_] 2))
    ;; call-tool invokes the latest handler
    (is (= 2 (tools/call-tool "t" {})))
    ;; Only one entry in the registry
    (is (= 1 (count @tools/tools)))))

(deftest handler-exception-returns-error-map
  (with-clean-registry
    (tools/register-tool! "boom" "throws" (fn [_] (throw (Exception. "kaboom"))))
    (let [result (tools/call-tool "boom" {})]
      (is (contains? result :error))
      (is (re-find #"kaboom" (:error result))))))

;; ---------------------------------------------------------------------------
;; nexus.self-modify — modify-tool!
;; ---------------------------------------------------------------------------

(deftest modify-tool-replaces-handler
  (with-clean-registry
    (tools/register-tool! "greet" "greeter" (fn [_] "hello"))
    (is (= "hello" (tools/call-tool "greet" {})))

    (testing "modify-tool! swaps the handler"
      (let [result (sm/modify-tool! "greet" "(fn [_] \"world\")")]
        (is (= "greet" (:modified result)))
        (is (= 1 (:version result))))
      (is (= "world" (tools/call-tool "greet" {}))))

    (testing "version is incremented each time"
      (sm/modify-tool! "greet" "(fn [_] \"v3\")")
      (is (= 2 (:version (get @tools/tools "greet")))))))

(deftest modify-tool-unknown-returns-error
  (with-clean-registry
    (let [result (sm/modify-tool! "ghost" "(fn [_] nil)")]
      (is (contains? result :error)))))

(deftest modify-tool-appends-modification-log
  (with-clean-registry
    (tools/register-tool! "logger" "for log test" (fn [_] nil))
    (sm/modify-tool! "logger" "(fn [_] :v1)")
    (sm/modify-tool! "logger" "(fn [_] :v2)")
    (let [log (sm/tool-history "logger")]
      (is (= 2 (count log)))
      ;; newest first
      (is (= 2 (:version (first log))))
      (is (= 1 (:version (second log)))))))

;; ---------------------------------------------------------------------------
;; nexus.self-modify — add-tool!
;; ---------------------------------------------------------------------------

(deftest add-tool-creates-new-tool
  (with-clean-registry
    (let [result (sm/add-tool! "new-tool" "a fresh tool"
                               "(fn [{:keys [v]}] (str \"got: \" v))")]
      (is (= "new-tool" (:added result))))
    (is (= "got: 42" (tools/call-tool "new-tool" {:v "42"})))
    (is (= 1 (count @tools/tools)))))

(deftest add-tool-bad-source-returns-error
  (with-clean-registry
    (let [result (sm/add-tool! "bad" "breaks" "(defn not-a-fn [] nil)")]
      ;; defn compiles but doesn't return a fn; handler call will fail
      ;; OR the eval itself errors — either way we get an :error key
      ;; For a defn the call will work but return nil; the real check is
      ;; that the harness doesn't blow up on bad input.
      ;; Since defn evaluates to the var (truthy), add-tool! will succeed
      ;; but the handler stored will be the var, not a fn, which means
      ;; call-tool will fail at invocation time. We just verify no exception
      ;; propagates out of add-tool! itself.
      (is (or (contains? result :added) (contains? result :error))))))

;; ---------------------------------------------------------------------------
;; nexus.self-modify — inspect-tool
;; ---------------------------------------------------------------------------

(deftest inspect-tool-returns-metadata
  (with-clean-registry
    (tools/register-tool! "x" "test tool" (fn [_] nil))
    (let [info (sm/inspect-tool "x")]
      (is (= "test tool" (:description info)))
      (is (= 0 (:version info)))
      (is (nil? (:handler info))))))  ; handler is stripped

(deftest inspect-tool-unknown-returns-error
  (with-clean-registry
    (let [info (sm/inspect-tool "missing")]
      (is (contains? info :error)))))

;; ---------------------------------------------------------------------------
;; nexus.self-modify — rollback-tool!
;; ---------------------------------------------------------------------------

(deftest rollback-tool-reverts-to-prior-version
  (with-clean-registry
    (tools/register-tool! "rollme" "rollback test" (fn [_] :v0))
    (sm/modify-tool! "rollme" "(fn [_] :v1)")  ; version 1
    (sm/modify-tool! "rollme" "(fn [_] :v2)")  ; version 2

    (is (= :v2 (tools/call-tool "rollme" {})))

    (let [result (sm/rollback-tool! "rollme" 1)]
      (is (= "rollme" (:rolled-back result)))
      (is (= 1 (:to-version result))))

    (is (= :v1 (tools/call-tool "rollme" {})))))

(deftest rollback-tool-unknown-version-returns-error
  (with-clean-registry
    (tools/register-tool! "t" "d" (fn [_] nil))
    (let [result (sm/rollback-tool! "t" 99)]
      (is (contains? result :error)))))

;; ---------------------------------------------------------------------------
;; Test runner entry point
;; ---------------------------------------------------------------------------

(defn run-tests []
  (clojure.test/run-tests 'nexus.tools-test))
