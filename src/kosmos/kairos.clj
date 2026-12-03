(ns kosmos.kairos
  (:require [clojure.string :as str]
            [clojure.tools.logging :as log]
            [com.stuartsierra.component :as component]
            [kosmos.kairos.util :as util]
            [kosmos.util :as u])
  (:import [java.util.concurrent TimeUnit RejectedExecutionException ScheduledThreadPoolExecutor]
           [java.time ZonedDateTime]))

(defn schedule-job [^ScheduledThreadPoolExecutor scheduler running-jobs {:keys [resolved-fn job-fn args delay interval time-unit parsed-cron] :as job}]
  (log/debugf "Scheduling job: %s" job)
  (let [job-name (str/join "-" [(name job-fn) (java.util.UUID/randomUUID)])

        job-runner (fn []
                     (swap! running-jobs assoc job-name job)
                     (try
                       (apply resolved-fn args)

                       (catch InterruptedException e
                         (.interrupt (Thread/currentThread))
                         (log/warn e "Job interrupted:" job-name)
                         (throw e))

                       (catch Exception e
                         (log/error e "Job execution failed:" job-name))

                       (finally
                         (swap! running-jobs dissoc job-name)))

                     (when (and parsed-cron (not (.isShutdown scheduler)))
                       (try
                         (schedule-job scheduler running-jobs job)
                         (catch RejectedExecutionException e
                           (when-not (.isShutdown scheduler)
                             (throw e))))))]

    (cond
      parsed-cron
      (let [now (ZonedDateTime/now)]
        (if-let [delay (util/millis-to-next-execution parsed-cron now)]
          (let [ned (util/next-execution parsed-cron now)]
            (log/debugf "%s: scheduling next cron trigger for %s, approximately %s from now"
                        job-name ned (util/human-readable delay))
            (.schedule scheduler ^Runnable job-runner
                       (long delay) TimeUnit/MILLISECONDS))
          (do
            (log/infof "%s: cron schedule exhausted" job-name)
            nil)))

      interval
      (.scheduleWithFixedDelay scheduler ^Runnable job-runner (long (or delay interval)) (long interval) time-unit)

      :else
      (.schedule scheduler ^Runnable job-runner (long (or delay 0)) time-unit))))

(defn prepare-job [job]
  (when-not (map? job) (throw (ex-info "Invalid job: expected a map" {:job job})))
  (let [{:keys [job-fn args delay interval cron units crontype]} job]
    (when-not (or (nil? args) (sequential? args))
      (throw (ex-info "Invalid args: expected a sequential collection" {:job job :args args})))
    (when (and cron (or delay interval))
      (throw (ex-info "Cannot specify a cron expression along with either delay or interval for a single job" {:job job})))
    (when (some? delay)
      (when-not (and (integer? delay) (<= 0 delay Long/MAX_VALUE))
        (throw (ex-info "Invalid delay: expected a nonnegative integer" {:job job :delay delay}))))
    (when (some? interval)
      (when-not (and (integer? interval) (<= 1 interval Long/MAX_VALUE))
        (throw (ex-info "Invalid interval: expected a positive integer" {:job job :interval interval}))))
    (let [time-unit (util/time-unit units)
          cron-type (util/cron-type crontype)
          parsed-cron (when (some? cron)
                        (try
                          (when-not (and (string? cron) (not (str/blank? cron)))
                            (throw (IllegalArgumentException. "Expected a nonempty cron expression")))

                          (let [parsed (util/parse-cron cron-type cron)]
                            (.validate parsed)
                            parsed)

                          (catch Exception e
                            (throw (ex-info "Invalid cron expression" {:job job :cron cron} e)))))
          resolved-fn (try
                        (when job-fn (u/resolve-symbol job-fn))
                        (catch Exception e
                          (throw (ex-info "Invalid job-fn: resolution failed" {:job job} e))))]
      (when (and parsed-cron (nil? (util/next-execution parsed-cron)))
        (throw (ex-info "No future cron execution" {:job job :cron cron})))
      (when-not (and (var? resolved-fn) (bound? resolved-fn) (ifn? @resolved-fn))
        (throw (ex-info "Invalid job-fn: expected a resolvable function" {:job job})))
      (cond-> (assoc job :resolved-fn resolved-fn :time-unit time-unit)
        parsed-cron (assoc :parsed-cron parsed-cron)))))

(defrecord SchedulerComponent []
  component/Lifecycle
  (start [{:keys [scheduler poolsize jobs wait-on-shutdown-secs] :as component}]
    (if scheduler
      component
      (let [_ (when-not (or (nil? jobs) (sequential? jobs))
                (throw (ex-info "Invalid jobs: expected a sequential collection" {:jobs jobs})))

            prepared-jobs (mapv prepare-job jobs)
            job-count (count jobs)

            poolsize (if (nil? poolsize) (.availableProcessors (Runtime/getRuntime)) poolsize)
            _ (when-not (and (integer? poolsize) (pos? poolsize) (<= poolsize Integer/MAX_VALUE))
                (throw (ex-info "Invalid poolsize: expected a positive integer" {:poolsize poolsize})))

            wait-on-shutdown-secs (if (nil? wait-on-shutdown-secs) 5 wait-on-shutdown-secs)
            _ (when-not (and (integer? wait-on-shutdown-secs) (<= 0 wait-on-shutdown-secs Long/MAX_VALUE))
                (throw (ex-info "Invalid wait-on-shutdown-secs: expected a nonnegative integer" {:wait-on-shutdown-secs wait-on-shutdown-secs})))

            scheduler (ScheduledThreadPoolExecutor. poolsize)
            running-jobs (atom {})]

        (try
          (log/infof "Initializing scheduler: [%s] threads and [%s] jobs"
                     poolsize job-count)

          (.setExecuteExistingDelayedTasksAfterShutdownPolicy scheduler false)

          (doseq [job prepared-jobs]
            (schedule-job scheduler running-jobs job))

          (assoc component
                 :scheduler scheduler
                 :running-jobs running-jobs
                 :wait-on-shutdown-secs wait-on-shutdown-secs)

          (catch Throwable t
            (.shutdownNow scheduler)
            (throw t))))))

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
