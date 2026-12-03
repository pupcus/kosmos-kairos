(ns kosmos.kairos-integration-test
  (:require [clojure.test :refer [deftest is]]
            [kosmos :as kosmos]
            [kosmos.kairos :as kairos]))

(defn integration-job []
  nil)

(deftest test-kosmos-integration
  (let [completed (promise)
        config {:scheduler
                {:kosmos/init :kosmos.kairos/SchedulerComponent
                 :jobs [{:job-fn :kosmos.kairos-integration-test/integration-job
                         :delay 0}]}}]
    (with-redefs [integration-job #(deliver completed :executed)]
      (kosmos/start! (kosmos/map->system config))
      (try
        (is (= :executed (deref completed 2000 :timeout)))
        (finally
          (kosmos/stop!))))))
