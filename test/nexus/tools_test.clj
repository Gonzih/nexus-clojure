(ns nexus.tools-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [nexus.tools :as tools]))

;;; ---------------------------------------------------------------------------
;;; Fixtures — reset shared atom state before each test
;;; ---------------------------------------------------------------------------

(defn reset-state! [f]
  (reset! tools/tools {})
  (f))

(use-fixtures :each reset-state!)

;;; ---------------------------------------------------------------------------
;;; register-tool!
;;; ---------------------------------------------------------------------------

(deftest register-tool-stores-required-keys
  (tools/register-tool! "greet" "Say hello" (fn [{:keys [name]}] (str "hello " name)))
  (let [tool (get @tools/tools "greet")]
    (testing "tool exists after registration"
      (is (some? tool)))
    (testing ":handler is a fn"
      (is (fn? (:handler tool))))
    (testing ":description is stored"
      (is (= "Say hello" (:description tool))))
    (testing ":version starts at 0"
      (is (= 0 (:version tool))))
    (testing ":source starts nil"
      (is (nil? (:source tool))))))

(deftest register-same-name-twice-replaces-tool
  (tools/register-tool! "dup" "first" (fn [_] "v1"))
  (tools/register-tool! "dup" "second" (fn [_] "v2"))
  (testing "description is replaced"
    (is (= "second" (get-in @tools/tools ["dup" :description]))))
  (testing "handler is replaced — call returns new result"
    (is (= "v2" (tools/call-tool "dup" {})))))

;;; ---------------------------------------------------------------------------
;;; call-tool
;;; ---------------------------------------------------------------------------

(deftest call-tool-invokes-handler-with-args
  (tools/register-tool! "adder" "add two numbers"
                        (fn [{:keys [a b]}] (+ a b)))
  (is (= 7 (tools/call-tool "adder" {:a 3 :b 4}))))

(deftest call-tool-unknown-tool-returns-error-map
  (let [result (tools/call-tool "no-such-tool" {})]
    (testing "returns a map"
      (is (map? result)))
    (testing "map contains :error key"
      (is (contains? result :error)))
    (testing ":error is a string"
      (is (string? (:error result))))))

(deftest call-tool-handler-exception-returns-error-map
  (tools/register-tool! "boom" "always throws"
                        (fn [_] (throw (ex-info "intentional" {}))))
  (let [result (tools/call-tool "boom" {})]
    (is (map? result))
    (is (contains? result :error))))
