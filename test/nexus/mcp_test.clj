(ns nexus.mcp-test
  "Unit tests for the MCP JSON-RPC dispatch layer.
   nexus.mcp/dispatch is private, accessed via the #' var trick."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [cheshire.core :as json]
            [nexus.tools :as tools]
            ;; load the ns so private vars are resolvable
            [nexus.mcp]))

;;; ---------------------------------------------------------------------------
;;; Helpers
;;; ---------------------------------------------------------------------------

(defn- dispatch
  "Call the private nexus.mcp/dispatch function with a raw JSON string."
  [json-str]
  (#'nexus.mcp/dispatch json-str))

(defn- req
  "Build a JSON-RPC 2.0 request string."
  ([id method]      (json/generate-string {"jsonrpc" "2.0" "id" id "method" method}))
  ([id method params] (json/generate-string {"jsonrpc" "2.0" "id" id "method" method "params" params})))

;;; ---------------------------------------------------------------------------
;;; Fixtures
;;; ---------------------------------------------------------------------------

(defn reset-tools! [f]
  (reset! tools/tools {})
  (f))

(use-fixtures :each reset-tools!)

;;; ---------------------------------------------------------------------------
;;; initialize
;;; ---------------------------------------------------------------------------

(deftest initialize-returns-capabilities
  (let [resp (dispatch (req 1 "initialize"))]
    (testing "jsonrpc version"
      (is (= "2.0" (get resp "jsonrpc"))))
    (testing "echo id"
      (is (= 1 (get resp "id"))))
    (testing "result has protocolVersion"
      (is (string? (get-in resp ["result" "protocolVersion"]))))
    (testing "result has capabilities map"
      (is (map? (get-in resp ["result" "capabilities"]))))
    (testing "result has serverInfo"
      (is (map? (get-in resp ["result" "serverInfo"]))))))

;;; ---------------------------------------------------------------------------
;;; tools/list
;;; ---------------------------------------------------------------------------

(deftest tools-list-returns-all-registered-tools
  (tools/register-tool! "tool-a" "Tool A" (fn [_] "a"))
  (tools/register-tool! "tool-b" "Tool B" (fn [_] "b"))
  (let [resp  (dispatch (req 2 "tools/list"))
        tlist (get-in resp ["result" "tools"])]
    (testing "result contains tools vector"
      (is (vector? tlist)))
    (testing "all registered tools are present"
      (let [names (set (map #(get % "name") tlist))]
        (is (contains? names "tool-a"))
        (is (contains? names "tool-b"))))))

(deftest tools-list-returns-empty-when-no-tools
  (let [resp  (dispatch (req 3 "tools/list"))
        tlist (get-in resp ["result" "tools"])]
    (is (= [] tlist))))

;;; ---------------------------------------------------------------------------
;;; tools/call
;;; ---------------------------------------------------------------------------

(deftest tools-call-invokes-named-tool
  (tools/register-tool! "upper" "uppercase" (fn [{:keys [text]}] (.toUpperCase ^String text)))
  (let [resp   (dispatch (req 4 "tools/call" {"name" "upper" "arguments" {"text" "hello"}}))
        content (get-in resp ["result" "content"])]
    (testing "no error"
      (is (nil? (get resp "error"))))
    (testing "content is a vector"
      (is (vector? content)))
    (testing "first content item is text"
      (is (= "HELLO" (get-in content [0 "text"]))))))

(deftest tools-call-missing-name-returns-error
  (let [resp (dispatch (req 5 "tools/call" {"arguments" {}}))]
    (is (contains? resp "error"))
    (is (= -32602 (get-in resp ["error" "code"])))))

(deftest tools-call-unknown-tool-returns-error
  (let [resp (dispatch (req 6 "tools/call" {"name" "no-such-tool" "arguments" {}}))]
    (is (contains? resp "error"))
    (is (= -32000 (get-in resp ["error" "code"])))))

;;; ---------------------------------------------------------------------------
;;; Unknown method
;;; ---------------------------------------------------------------------------

(deftest unknown-method-returns-method-not-found-error
  (let [resp (dispatch (req 7 "bogus/method"))]
    (testing "error key present"
      (is (contains? resp "error")))
    (testing "error code is -32601"
      (is (= -32601 (get-in resp ["error" "code"]))))))

;;; ---------------------------------------------------------------------------
;;; ping
;;; ---------------------------------------------------------------------------

(deftest ping-returns-empty-result
  (let [resp (dispatch (req 8 "ping"))]
    (is (= {} (get resp "result")))))

;;; ---------------------------------------------------------------------------
;;; Notification (no id) — no response
;;; ---------------------------------------------------------------------------

(deftest notification-returns-nil
  (let [json-str (json/generate-string {"jsonrpc" "2.0" "method" "notifications/initialized"})
        resp     (dispatch json-str)]
    (is (nil? resp))))
