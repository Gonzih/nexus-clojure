(ns nexus.test-runner
  (:require [clojure.test :as t]
            nexus.tools-test))

(defn -main [& _args]
  (let [{:keys [fail error]} (t/run-tests 'nexus.tools-test)]
    (System/exit (if (pos? (+ fail error)) 1 0))))
