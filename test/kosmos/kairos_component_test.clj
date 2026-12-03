(ns kosmos.kairos-component-test
  (:require [clojure.test :refer [deftest is testing]]
            [com.stuartsierra.component :as component]
            [kosmos.kairos :as kairos]
            [kosmos.kairos.util :as util]))

(defn- prepare-test-job [{:keys [resolved-fn] :as job}]
  (-> job
      (assoc :job-fn :clojure.core/rand)
      kairos/prepare-job
      (assoc :job-fn (:job-fn job)
             :resolved-fn resolved-fn)))

(defn- schedule-test-job [scheduler running-jobs job]
  (kairos/schedule-job scheduler
                       running-jobs
                       (prepare-test-job job)))

(deftest test-one-shot-job
  (let [completed (promise)
        scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})]
    (try
      (schedule-test-job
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
      (schedule-test-job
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
      (schedule-test-job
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
            (schedule-test-job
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
            (schedule-test-job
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
            (schedule-test-job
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
      (schedule-test-job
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
      (schedule-test-job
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

        (schedule-test-job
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
                (schedule-test-job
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

(deftest test-stop-idempotency
  (let [c (kairos/map->SchedulerComponent {:jobs []})]
    (testing "Stopping an unstarted component"
      (is (identical? c (component/stop c))))

    (testing "Stopping an already stopped component"
      (let [started (component/start c)
            stopped (component/stop started)]
        (is (identical? stopped (component/stop stopped)))))))

(deftest test-start-idempotency
  (let [c (kairos/map->SchedulerComponent {:jobs []})
        started (component/start c)
        restarted (component/start started)]
    (try
      (is (identical? started restarted))
      (is (identical? (:scheduler started)
                      (:scheduler restarted)))
      (finally
        (component/stop started)
        (when-not (identical? started restarted)
          (component/stop restarted))))))

(deftest test-startup-failure-cleanup
  (let [executor (atom nil)
        c (kairos/map->SchedulerComponent
           {:jobs [{:job-fn :clojure.core/rand}]})]

    (with-redefs [kairos/schedule-job
                  (fn [scheduler _ _]
                    (reset! executor scheduler)
                    (throw (ex-info "Scheduling failed" {})))]

      (try
        (is (thrown-with-msg?
             clojure.lang.ExceptionInfo
             #"Scheduling failed"
             (component/start c)))

        (is (some? @executor))
        (is (.isShutdown @executor))

        (finally
          (when-let [scheduler @executor]
            (.shutdownNow scheduler)))))))


(deftest test-cron-rescheduling-during-shutdown
  (let [scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})
        release (promise)]
    (try
      (let [scheduled
            (schedule-test-job
             scheduler
             running-jobs
             {:job-fn :test-shutdown-race
              :resolved-fn #(deref release 5000 :timeout)
              :cron "*/1 * * * * ?"
              :crontype :quartz})]

        (with-redefs [kairos/schedule-job
                      (fn [executor _ _]
                        (.shutdown executor)
                        (throw
                         (java.util.concurrent.RejectedExecutionException.)))]

          (deliver release true)

          (is (nil? (.get scheduled 5
                          java.util.concurrent.TimeUnit/SECONDS)))
          (is (.isShutdown scheduler))
          (is (empty? @running-jobs))))

      (finally
        (.shutdownNow scheduler)))))

(deftest test-interrupted-shutdown
  (let [started (component/start
                 (kairos/map->SchedulerComponent {:jobs []}))
        scheduler (:scheduler started)
        entered (promise)
        release (promise)]
    (try
      (schedule-test-job
       scheduler
       (:running-jobs started)
       {:job-fn :test-interrupted-shutdown
        :resolved-fn (fn []
                       (deliver entered true)
                       @release)
        :delay 0})

      (is (= true (deref entered 2000 :timeout)))

      (.interrupt (Thread/currentThread))

      (let [stopping (component/stop started)]
        (is (.isInterrupted (Thread/currentThread)))
        (is (.isShutdown scheduler))
        (is (identical? scheduler (:scheduler stopping)))
        (is (identical? (:running-jobs started)
                        (:running-jobs stopping)))

        ;; Clear interruption before attempting shutdown again.
        (Thread/interrupted)
        (deliver release true)

        (let [stopped (component/stop stopping)]
          (is (.isTerminated scheduler))
          (is (nil? (:scheduler stopped)))
          (is (nil? (:running-jobs stopped)))))

      (finally
        (Thread/interrupted)
        (deliver release true)
        (.shutdownNow scheduler)))))

(deftest test-shutdown-timeout
  (let [started (component/start
                 (kairos/map->SchedulerComponent
                  {:jobs []
                   :wait-on-shutdown-secs 0}))
        scheduler (:scheduler started)
        entered (promise)
        release (promise)]
    (try
      (schedule-test-job
       scheduler
       (:running-jobs started)
       {:job-fn :test-shutdown-timeout
        :resolved-fn
        (fn []
          (deliver entered true)
          (loop []
            (when-not (try
                        @release
                        (catch InterruptedException _
                          false))
              (recur))))
        :delay 0})

      (is (= true (deref entered 2000 :timeout)))

      (let [stopping (component/stop started)]
        (is (.isShutdown scheduler))
        (is (not (.isTerminated scheduler)))
        (is (identical? scheduler (:scheduler stopping)))
        (is (identical? (:running-jobs started)
                        (:running-jobs stopping))))

      (finally
        (deliver release true)
        (.shutdownNow scheduler)
        (.awaitTermination scheduler 2
                           java.util.concurrent.TimeUnit/SECONDS)))))


(deftest test-pool-sizing
  (let [jobs (vec (repeat 5 {:job-fn :clojure.core/rand
                             :delay 1
                             :units :hours}))]

    (testing "Explicit pool size is respected"
      (let [c (component/start
               (kairos/map->SchedulerComponent
                {:jobs jobs :poolsize 2}))]
        (try
          (is (= 2 (.getCorePoolSize (:scheduler c))))
          (finally
            (component/stop c)))))

    (testing "Default pool size is based on available processors"
      (let [c (component/start
               (kairos/map->SchedulerComponent
                {:jobs jobs}))]
        (try
          (is (= (.availableProcessors (Runtime/getRuntime))
                 (.getCorePoolSize (:scheduler c))))
          (finally
            (component/stop c)))))))

(deftest test-invalid-poolsize
  (doseq [poolsize [0 -1 2.5 "4" false 2147483648]]
    (testing (str "Invalid poolsize: " (pr-str poolsize))
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Invalid poolsize"
           (component/start
            (kairos/map->SchedulerComponent
             {:jobs []
              :poolsize poolsize})))))))

(deftest test-exhausted-cron-schedule
  (let [scheduler (java.util.concurrent.ScheduledThreadPoolExecutor. 1)
        running-jobs (atom {})
        job (prepare-test-job
             {:job-fn :test-exhausted-cron
              :resolved-fn (fn [])
              :cron "*/1 * * * * ?"
              :crontype :quartz})]
    (try
      (with-redefs [util/millis-to-next-execution
                    (constantly nil)]
        (is (nil? (kairos/schedule-job scheduler running-jobs job)))
        (is (.isEmpty (.getQueue scheduler)))
        (is (empty? @running-jobs)))
      (finally
        (.shutdownNow scheduler)))))
