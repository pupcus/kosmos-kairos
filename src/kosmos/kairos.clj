(ns kosmos.kairos
  (:require
   [clojure.string :as str]
   [clojure.tools.logging :as log]
   [com.stuartsierra.component :as component]
   [cronjure.core :as cron]
   [cronjure.definitions :as cron.def]
   [kosmos.kairos.util :as util]
   [kosmos.util :as u])
  (:import (java.util.concurrent TimeUnit Executors RejectedExecutionException ScheduledThreadPoolExecutor)))

(defn schedule-job [^ScheduledThreadPoolExecutor scheduler running-jobs {:keys [resolved-fn job-fn delay interval units cron crontype] :or {units :seconds crontype :unix} :as job}]
  (log/debugf "Scheduling job: %s" job)
  (let [job-name (str/join "-" [(name job-fn) (java.util.UUID/randomUUID)])

        job-runner (fn []
                     (swap! running-jobs assoc job-name job)
                     (try
                       (resolved-fn)

                       (catch InterruptedException e
                         (.interrupt (Thread/currentThread))
                         (log/warn e "Job interrupted:" job-name)
                         (throw e))

                       (catch Exception e
                         (log/error e "Job execution failed:" job-name))

                       (finally
                         (swap! running-jobs dissoc job-name)))

                     (when (and cron (not (.isShutdown scheduler)))
                       (try
                         (schedule-job scheduler running-jobs job)
                         (catch RejectedExecutionException e
                           (when-not (.isShutdown scheduler)
                             (throw e))))))]

    (cond
      cron
      (let [parsed-cron (cron/parse (util/cron-type crontype) cron)
            ned         (util/next-execution parsed-cron)
            delay       (cron/time-to-next-execution parsed-cron :millis)]
        (log/debugf "%s: scheduling next cron trigger for %s, approximately %s from now" job-name ned (util/human-readable delay))
        (.schedule scheduler ^Runnable job-runner (long delay) TimeUnit/MILLISECONDS))

      interval
      (.scheduleWithFixedDelay scheduler ^Runnable job-runner (long (or delay interval)) (long interval) (util/time-unit units))

      :else
      (.schedule scheduler ^Runnable job-runner (long (or delay 0)) (util/time-unit units)))))

(defn validate-jobs [jobs]
  (doseq [{:keys [delay interval cron] :as job} jobs]
    (when (and cron (or delay interval))
      (throw
       (ex-info
        "Cannot specify a cron expression along with either delay or interval for a single job"
        {:job job})))))

(defrecord SchedulerComponent []
  component/Lifecycle
  (start [{:keys [scheduler poolsize jobs] :as component}]
    (if scheduler
      component
      (do
        (validate-jobs jobs)

        (let [job-count (count jobs)
              poolsize (if (nil? poolsize) (.availableProcessors (Runtime/getRuntime)) poolsize)
              _ (when-not (and (integer? poolsize) (pos? poolsize) (<= poolsize Integer/MAX_VALUE))
                  (throw (ex-info "Invalid poolsize: expected a positive integer" {:poolsize poolsize})))
              scheduler (ScheduledThreadPoolExecutor. poolsize)
              running-jobs (atom {})]

          (try
            (log/infof "Initializing scheduler: [%s] threads and [%s] jobs"
                       poolsize job-count)

            (.setExecuteExistingDelayedTasksAfterShutdownPolicy scheduler false)

            (doseq [{:keys [job-fn] :as job} jobs]
              (schedule-job scheduler
                            running-jobs
                            (assoc job :resolved-fn (u/resolve-symbol job-fn))))

            (assoc component
                   :scheduler scheduler
                   :running-jobs running-jobs)

            (catch Throwable t
              (.shutdownNow scheduler)
              (throw t)))))))

  (stop [{:keys [^ScheduledThreadPoolExecutor scheduler
                 wait-on-shutdown-secs]
          :or {wait-on-shutdown-secs 5}
          :as component}]
    (if-not scheduler
      component
      (do
        (log/info "Stopping scheduler component.")
        (.shutdown scheduler)
        (try
          (let [terminated (.awaitTermination
                            scheduler
                            wait-on-shutdown-secs
                            TimeUnit/SECONDS)]
            (if terminated
              (dissoc component :scheduler :running-jobs)
              (let [pending (.shutdownNow scheduler)
                    terminated (.awaitTermination scheduler
                                                  wait-on-shutdown-secs
                                                  TimeUnit/SECONDS)]
                (if terminated
                  (-> component
                      (assoc :pending pending)
                      (dissoc :scheduler :running-jobs))
                  (do
                    (log/warn "Scheduler failed to terminate after forced shutdown")
                    (assoc component :pending pending))))))
          (catch InterruptedException e
            (let [pending (try
                            (.shutdownNow scheduler)
                            (finally
                              (.interrupt (Thread/currentThread))))]
              (log/warn e "Scheduler shutdown interrupted")
              (assoc component :pending pending))))))))
