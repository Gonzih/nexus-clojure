(ns nexus.memory-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [nexus.memory :as mem]))

;;; ---------------------------------------------------------------------------
;;; Fixtures — reset memory atom before each test
;;; ---------------------------------------------------------------------------

(defn reset-memory! [f]
  (reset! mem/memory {})
  (f))

(use-fixtures :each reset-memory!)

;;; ---------------------------------------------------------------------------
;;; remember!
;;; ---------------------------------------------------------------------------

(deftest remember-stores-value
  (let [result (mem/remember! "k" "v")]
    (testing "returns :remembered key"
      (is (= "k" (:remembered result))))
    (testing "returns :value"
      (is (= "v" (:value result))))))

(deftest remember-stores-with-timestamp
  (mem/remember! "ts-key" 42)
  (let [entry (get @mem/memory "ts-key")]
    (testing ":updated-at is a positive long"
      (is (pos? (:updated-at entry))))))

(deftest remember-overwrites-existing
  (mem/remember! "key" "first")
  (mem/remember! "key" "second")
  (is (= "second" (:value (get @mem/memory "key")))))

;;; ---------------------------------------------------------------------------
;;; recall
;;; ---------------------------------------------------------------------------

(deftest recall-returns-stored-entry
  (mem/remember! "foo" {:nested "data"})
  (let [entry (mem/recall "foo")]
    (testing "entry is a map"
      (is (map? entry)))
    (testing ":value matches stored value"
      (is (= {:nested "data"} (:value entry))))
    (testing ":updated-at present"
      (is (contains? entry :updated-at)))))

(deftest recall-returns-nil-for-absent-key
  (is (nil? (mem/recall "does-not-exist"))))

;;; ---------------------------------------------------------------------------
;;; forget!
;;; ---------------------------------------------------------------------------

(deftest forget-removes-existing-key
  (mem/remember! "to-forget" "bye")
  (let [result (mem/forget! "to-forget")]
    (testing "returns :forgotten key"
      (is (= "to-forget" (:forgotten result))))
    (testing "key no longer present"
      (is (nil? (mem/recall "to-forget"))))))

(deftest forget-unknown-key-returns-error
  (let [result (mem/forget! "never-stored")]
    (testing "returns :error"
      (is (contains? result :error)))
    (testing ":error is a string"
      (is (string? (:error result))))))

;;; ---------------------------------------------------------------------------
;;; recall-all
;;; ---------------------------------------------------------------------------

(deftest recall-all-returns-full-snapshot
  (mem/remember! "a" 1)
  (mem/remember! "b" 2)
  (let [all (mem/recall-all)]
    (testing "returns a map"
      (is (map? all)))
    (testing "contains both keys"
      (is (contains? all "a"))
      (is (contains? all "b")))))

(deftest recall-all-empty-when-fresh
  (is (= {} (mem/recall-all))))
