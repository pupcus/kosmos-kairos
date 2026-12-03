(ns kosmos.kairos-component-test
  (:require [clojure.test :refer [deftest is testing]]
            [com.stuartsierra.component :as component]
            [kosmos.kairos :as kairos]))

(deftest test-one-shot-job
  (let [completed (promise)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})]
    (try
      (kairos/schedule-job
       scheduler
       running-jobs
       {:job-fn :test-job
        :resolved-fn #(deliver completed :executed)
        :delay 10
        :units :millis})

      (testing "Job executes successfully"
        (is (= :executed (deref completed 2000 :timeout))))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-interval-job-exception-recovery
  (let [calls (atom 0)
        completed (promise)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})]
    (try
      (kairos/schedule-job
       scheduler
       running-jobs
       {:job-fn :test-interval-job
        :resolved-fn (fn []
                       (case (swap! calls inc)
                         1 (throw (ex-info "Intentional test exception" {}))
                         2 (deliver completed :recovered)
                         nil))
        :delay 0
        :interval 10
        :units :millis})

      (is (= :recovered (deref completed 2000 :timeout)))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-cron-job-exception-recovery
  (let [calls (atom 0)
        completed (promise)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})]
    (try
      (kairos/schedule-job
       scheduler
       running-jobs
       {:job-fn :test-cron-job
        :resolved-fn (fn []
                       (case (swap! calls inc)
                         1 (throw (ex-info "Intentional test exception" {}))
                         2 (deliver completed :recovered)
                         nil))
        :cron "*/1 * * * * ?"
        :crontype :quartz})

      (is (= :recovered (deref completed 5000 :timeout)))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-running-job-cleanup
  (let [observed (promise)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})]
    (try
      (let [scheduled
            (kairos/schedule-job
             scheduler
             running-jobs
             {:job-fn :test-cleanup
              :resolved-fn (fn []
                             (deliver observed @running-jobs)
                             (throw (ex-info "Intentional exception" {})))
              :delay 0})]

        (is (= 1 (count (deref observed 2000 {}))))

        ;; Wait for execution and cleanup to complete.
        (.get scheduled 2 java.util.concurrent.TimeUnit/SECONDS)

        (is (empty? @running-jobs)))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-interval-job-interruption
  (let [calls (atom 0)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})]
    (try
      (let [scheduled
            (kairos/schedule-job
             scheduler
             running-jobs
             {:job-fn :test-interrupted-job
              :resolved-fn (fn []
                             (swap! calls inc)
                             (throw (InterruptedException.
                                     "Intentional interruption")))
              :delay 0
              :interval 10
              :units :millis})]

        (is (thrown? java.util.concurrent.ExecutionException
                     (.get scheduled 2 java.util.concurrent.TimeUnit/SECONDS)))

        (is (.isDone scheduled))
        (is (= 1 @calls))
        (is (empty? @running-jobs)))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-interval-job-error
  (let [calls (atom 0)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})]
    (try
      (let [scheduled
            (kairos/schedule-job
             scheduler
             running-jobs
             {:job-fn :test-error-job
              :resolved-fn (fn []
                             (swap! calls inc)
                             (throw (AssertionError.
                                     "Intentional error")))
              :delay 0
              :interval 10
              :units :millis})]

        (is (thrown? java.util.concurrent.ExecutionException
                     (.get scheduled 2 java.util.concurrent.TimeUnit/SECONDS)))

        (is (.isDone scheduled))
        (is (= 1 @calls))
        (is (empty? @running-jobs)))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-interval-job-no-overlap
  (let [active (atom 0)
        peak (atom 0)
        completed (java.util.concurrent.CountDownLatch. 3)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 2)
        running-jobs (atom {})]
    (try
      (kairos/schedule-job
       scheduler
       running-jobs
       {:job-fn :test-non-overlapping-job
        :resolved-fn (fn []
                       (let [n (swap! active inc)]
                         (swap! peak max n)
                         (try
                           (Thread/sleep 50)
                           (finally
                             (swap! active dec)
                             (.countDown completed)))))
        :delay 0
        :interval 10
        :units :millis})

      (is (.await completed 2 java.util.concurrent.TimeUnit/SECONDS))
      (is (= 1 @peak))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-cron-job-no-overlap
  (let [active (atom 0)
        peak (atom 0)
        completed (java.util.concurrent.CountDownLatch. 2)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 2)
        running-jobs (atom {})]
    (try
      (kairos/schedule-job
       scheduler
       running-jobs
       {:job-fn :test-non-overlapping-cron-job
        :resolved-fn (fn []
                       (let [n (swap! active inc)]
                         (swap! peak max n)
                         (try
                           (Thread/sleep 1500)
                           (finally
                             (swap! active dec)
                             (.countDown completed)))))
        :cron "*/1 * * * * ?"
        :crontype :quartz})

      (is (.await completed 8 java.util.concurrent.TimeUnit/SECONDS))
      (is (= 1 @peak))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-scheduler-instance-isolation
  (let [config {:jobs [{:job-fn :clojure.core/identity
                        :delay 1
                        :units :hours}]}
        c1 (component/start (kairos/map->SchedulerComponent config))
        c2 (component/start (kairos/map->SchedulerComponent config))]
    (try
      (is (not (identical? (:scheduler c1)
                           (:scheduler c2))))

      (is (not (identical? (:running-jobs c1)
                           (:running-jobs c2))))

      (let [stopped (component/stop c1)
            completed (promise)]

        (is (.isTerminated (:scheduler c1)))
        (is (nil? (:scheduler stopped)))
        (is (nil? (:running-jobs stopped)))
        (is (not (.isShutdown (:scheduler c2))))

        (kairos/schedule-job
         (:scheduler c2)
         (:running-jobs c2)
         {:job-fn :test-isolation
          :resolved-fn #(deliver completed :executed)
          :delay 0})

        (is (= :executed (deref completed 2000 :timeout))))

      (finally
        (.shutdownNow (:scheduler c1))
        (.shutdownNow (:scheduler c2))))))

(deftest test-cron-dialects
  (doseq [[crontype expression]
          [[:unix   "* * * * *"]
           [:quartz "0 * * * * ?"]
           [:spring "0 * * * * *"]
           [:cron4j "* * * * *"]]]
    (testing (name crontype)
      (let [scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
            running-jobs (atom {})]
        (try
          (let [scheduled
                (kairos/schedule-job
                 scheduler
                 running-jobs
                 {:job-fn :test-cron-dialect
                  :resolved-fn (fn [])
                  :cron expression
                  :crontype crontype})]
            (is (instance? java.util.concurrent.ScheduledFuture
                           scheduled)))
          (finally
            (.shutdownNow scheduler)))))))
