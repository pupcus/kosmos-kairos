(ns kosmos.kairos-integration-test
  (:require [clojure.test :refer [deftest is]]
            [com.stuartsierra.component :as component]
            [kosmos]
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

(def args-result (atom nil))

(defn capture-args [& args]
  (deliver @args-result (vec args)))

(deftest job-args-execution-test
  (let [result (promise)]
    (reset! args-result result)
    (let [scheduler
          (component/start
           (kairos/map->SchedulerComponent
            {:jobs [{:job-fn 'kosmos.kairos-integration-test/capture-args
                     :args [42 :ad {:force? true}]
                     :delay 0}]}))]
      (try
        (is (= [42 :ad {:force? true}]
               (deref result 1000 ::timeout)))
        (finally
          (component/stop scheduler))))))
