(ns nexus.planning-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [nexus.planning :as plan]))

;;; ---------------------------------------------------------------------------
;;; Fixtures — reset plans atom before each test
;;; ---------------------------------------------------------------------------

(defn reset-plans! [f]
  (reset! plan/plans {})
  (f))

(use-fixtures :each reset-plans!)

;;; ---------------------------------------------------------------------------
;;; create-plan!
;;; ---------------------------------------------------------------------------

(deftest create-plan-returns-plan-with-id
  (let [steps [{:id "s1" :description "do thing"}]
        result (plan/create-plan! "my goal" steps)]
    (testing "no :error"
      (is (not (contains? result :error))))
    (testing ":plan-id present"
      (is (string? (:id result))))
    (testing ":goal stored"
      (is (= "my goal" (:goal result))))
    (testing ":created-at is a positive long"
      (is (pos? (:created-at result))))))

(deftest create-plan-normalises-steps
  (let [steps [{:id "s1" :description "first"}
               {:id "s2" :description "second" :depends-on ["s1"]}]
        result (plan/create-plan! "goal" steps)]
    (testing "steps have :status :pending by default"
      (is (every? #(= :pending (:status %)) (:steps result))))
    (testing "missing :depends-on defaults to []"
      (let [s1 (first (:steps result))]
        (is (= [] (:depends-on s1)))))))

(deftest create-plan-stores-in-atom
  (let [result (plan/create-plan! "stored" [{:id "x" :description "x"}])]
    (is (contains? @plan/plans (:id result)))))

(deftest create-plan-invalid-goal-returns-error
  (let [result (plan/create-plan! 42 [])]
    (is (contains? result :error))))

(deftest create-plan-invalid-steps-returns-error
  (let [result (plan/create-plan! "goal" "not-a-seq")]
    (is (contains? result :error))))

(deftest create-plan-step-missing-id-returns-error
  (let [result (plan/create-plan! "goal" [{:description "no id here"}])]
    (is (contains? result :error))))

;;; ---------------------------------------------------------------------------
;;; update-step!
;;; ---------------------------------------------------------------------------

(deftest update-step-changes-status
  (let [{:keys [id]} (plan/create-plan! "g" [{:id "s1" :description "step"}])
        updated       (plan/update-step! id "s1" :done)]
    (testing "no :error"
      (is (not (contains? updated :error))))
    (testing "step status is :done"
      (let [s1 (first (filter #(= "s1" (:id %)) (:steps updated)))]
        (is (= :done (:status s1)))))))

(deftest update-step-invalid-plan-id-returns-error
  (let [result (plan/update-step! "no-such-plan" "s1" :done)]
    (is (contains? result :error))))

(deftest update-step-invalid-status-returns-error
  (let [{:keys [id]} (plan/create-plan! "g" [{:id "s1" :description "s"}])]
    (let [result (plan/update-step! id "s1" :banana)]
      (is (contains? result :error)))))

;;; ---------------------------------------------------------------------------
;;; get-plan
;;; ---------------------------------------------------------------------------

(deftest get-plan-returns-stored-plan
  (let [{:keys [id]} (plan/create-plan! "retrieve me" [{:id "r1" :description "r"}])
        fetched       (plan/get-plan id)]
    (testing "no :error"
      (is (not (contains? fetched :error))))
    (testing ":goal matches"
      (is (= "retrieve me" (:goal fetched))))))

(deftest get-plan-unknown-id-returns-error
  (let [result (plan/get-plan "no-such-plan")]
    (is (contains? result :error))))

;;; ---------------------------------------------------------------------------
;;; list-plans
;;; ---------------------------------------------------------------------------

(deftest list-plans-returns-summaries
  (plan/create-plan! "plan A" [{:id "a1" :description "a"}])
  (plan/create-plan! "plan B" [{:id "b1" :description "b"}])
  (let [summaries (plan/list-plans)]
    (testing "returns a sequence"
      (is (sequential? summaries)))
    (testing "two plans listed"
      (is (= 2 (count summaries))))
    (testing "each summary has :id :goal :step-count"
      (doseq [s summaries]
        (is (string? (:id s)))
        (is (string? (:goal s)))
        (is (pos? (:step-count s)))))))

(deftest list-plans-empty-when-no-plans
  (is (empty? (plan/list-plans))))
