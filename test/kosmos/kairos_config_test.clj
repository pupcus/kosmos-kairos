(ns kosmos.kairos-config-test
  (:require [clojure.test :refer [deftest is testing]]
            [com.stuartsierra.component :as component]
            [kosmos.kairos :as kairos]))

(deftest test-prepare-job-function
  (testing "A valid job function is resolved"
    (let [job (kairos/prepare-job
               {:job-fn :clojure.core/rand})]
      (is (= #'clojure.core/rand (:resolved-fn job)))
      (is (= :clojure.core/rand (:job-fn job)))))

  (testing "A missing job function is rejected"
    (is (thrown-with-msg?
         clojure.lang.ExceptionInfo
         #"Invalid job-fn"
         (kairos/prepare-job {}))))

  (testing "An unresolvable job function is rejected"
    (is (thrown-with-msg?
         clojure.lang.ExceptionInfo
         #"Invalid job-fn"
         (kairos/prepare-job
          {:job-fn :clojure.core/nonexistent-function})))))

(deftest test-incompatible-scheduling-modes
  (doseq [options [{:cron "* * * * *" :delay 10}
                   {:cron "* * * * *" :interval 10}
                   {:cron "* * * * *" :delay 10 :interval 20}]]
    (is (thrown-with-msg?
         clojure.lang.ExceptionInfo
         #"Cannot specify a cron expression"
         (kairos/prepare-job
          (assoc options :job-fn :clojure.core/rand))))))

(deftest test-invalid-delay
  (doseq [delay [-1 1.5 "10" false (inc' Long/MAX_VALUE)]]
    (testing (str "Invalid delay: " (pr-str delay))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid delay"
           (kairos/prepare-job
            {:job-fn :clojure.core/rand
             :delay delay}))))))

(deftest test-invalid-interval
  (doseq [interval [0 -1 1.5 "10" false (inc' Long/MAX_VALUE)]]
    (testing (str "Invalid interval: " (pr-str interval))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid interval"
           (kairos/prepare-job
            {:job-fn :clojure.core/rand
             :interval interval}))))))

(deftest test-invalid-time-unit
  (doseq [units [:invalid :milliseonds "unknown" 42 false]]
    (testing (str "Invalid units: " (pr-str units))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid units"
           (kairos/prepare-job
            {:job-fn :clojure.core/rand
             :delay 10
             :units units}))))))

(deftest test-invalid-crontype
  (doseq [crontype [:invalid :quatrz "unknown" 42 false]]
    (testing (str "Invalid crontype: " (pr-str crontype))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid crontype"
           (kairos/prepare-job
            {:job-fn :clojure.core/rand
             :cron "* * * * *"
             :crontype crontype}))))))

(deftest test-invalid-cron-expression
  (doseq [expression ["" "invalid" "61 * * * *" 42 false]]
    (testing (str "Invalid cron expression: " (pr-str expression))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid cron expression"
           (kairos/prepare-job
            {:job-fn :clojure.core/rand
             :cron expression}))))))

(deftest test-valid-cron-expressions
  (doseq [[crontype expression]
          [[:unix   "* * * * *"]
           [:quartz "*/10 * * * * ?"]
           [:spring "*/10 * * * * *"]
           [:cron4j "* * * * *"]]]
    (testing (name crontype)
      (let [job (kairos/prepare-job
                 {:job-fn :clojure.core/rand
                  :cron expression
                  :crontype crontype})]
        (is (instance? com.cronutils.model.Cron
                       (:parsed-cron job)))
        (is (= expression (:cron job)))))))

(deftest test-prepared-time-unit
  (doseq [[units expected]
          [[nil     java.util.concurrent.TimeUnit/SECONDS]
           [:secs   java.util.concurrent.TimeUnit/SECONDS]
           [:millis java.util.concurrent.TimeUnit/MILLISECONDS]
           [:hours  java.util.concurrent.TimeUnit/HOURS]
           ["MINUTES" java.util.concurrent.TimeUnit/MINUTES]]]
    (testing (str "Time unit: " (pr-str units))
      (is (= expected
             (:time-unit
              (kairos/prepare-job
               {:job-fn :clojure.core/rand
                :units units})))))))

(deftest test-invalid-shutdown-timeout
  (doseq [timeout [-1 1.5 "5" false (inc' Long/MAX_VALUE)]]
    (testing (str "Invalid shutdown timeout: " (pr-str timeout))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid wait-on-shutdown-secs"
           (component/start
            (kairos/map->SchedulerComponent
             {:jobs []
              :wait-on-shutdown-secs timeout})))))))

(deftest test-invalid-jobs-collection
  (doseq [jobs [{} #{} "jobs" 42 false]]
    (testing (str "Invalid jobs: " (pr-str jobs))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid jobs"
           (component/start
            (kairos/map->SchedulerComponent
             {:jobs jobs})))))))

(deftest test-invalid-job-map
  (doseq [job [nil 42 false "job" [] :job]]
    (testing (str "Invalid job: " (pr-str job))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid job: expected a map"
           (kairos/prepare-job job))))))

(deftest test-validation-before-activation
  (let [scheduled (atom [])
        config {:jobs [{:job-fn :clojure.core/rand}
                       {:job-fn :clojure.core/rand
                        :interval -1}]}]
    (with-redefs [kairos/schedule-job
                  (fn [_ _ job]
                    (swap! scheduled conj job))]
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid interval"
           (component/start
            (kairos/map->SchedulerComponent config))))

      (is (empty? @scheduled)))))

(deftest test-exhausted-cron-configuration
  (is (thrown-with-msg?
       clojure.lang.ExceptionInfo
       #"No future cron execution"
       (kairos/prepare-job
        {:job-fn :clojure.core/rand
         :cron "0 0 12 1 1 ? 2000"
         :crontype :quartz}))))

(deftest job-args-validation-test
  (let [job {:job-fn 'clojure.core/println}]

    (testing "Valid argument collections"
      (doseq [args [nil [] [1 2 3] '(1 2 3)
                    [:ad {:force? true}]]]
        (is (= args
               (:args (kairos/prepare-job
                       (assoc job :args args)))))))

    (testing "Arguments may be omitted"
      (is (nil? (:args (kairos/prepare-job job)))))

    (testing "Invalid argument collections"
      (doseq [args [42 "hello" :foo {:a 1} #{1 2} false]]
        (is (thrown-with-msg?
             clojure.lang.ExceptionInfo
             #"Invalid args"
             (kairos/prepare-job
              (assoc job :args args))))))))
