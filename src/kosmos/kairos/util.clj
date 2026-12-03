(ns kosmos.kairos.util
  (:require [clojure.string :as str])
  (:import [com.cronutils.model CronType]
           [com.cronutils.model Cron]
           [com.cronutils.model.definition CronDefinitionBuilder]
           [com.cronutils.model.time ExecutionTime]
           [com.cronutils.parser CronParser]
           [java.time ZonedDateTime]
           [java.util.concurrent TimeUnit]))

(defn parse-cron
  [^CronType cron-type ^String expression]
  (let [definition (CronDefinitionBuilder/instanceDefinitionFor
                    cron-type)
        parser (CronParser. definition)]
    (.parse parser expression)))

(defn human-readable
  ([start stop]
   (human-readable (- stop start)))

  ([elapsed]
   (let [hours   (quot elapsed 3600000)
         minutes (rem (quot elapsed 60000) 60)
         seconds (rem (quot elapsed 1000) 60)
         millis  (rem elapsed 1000)
         parts   [[:hrs hours]
                  [:mins minutes]
                  [:secs seconds]
                  [:ms millis]]]
     (str elapsed " ms total ["
          (str/join " "
                    (for [[unit value] parts
                          :when (pos? value)]
                      (str value " " (name unit))))
          "]"))))

(defn time-unit
  (^TimeUnit []
   TimeUnit/SECONDS)

  (^TimeUnit [units]
   (if (some? units)
     (let [normalized (if (or (keyword? units)
                              (symbol? units)
                              (string? units))
                        (keyword (str/lower-case (name units)))
                        units)]
       (case normalized
         (:s :sec :secs :second :seconds)
         TimeUnit/SECONDS

         (:d :day :days :sols)
         TimeUnit/DAYS

         (:h :hr :hrs :hour :hours)
         TimeUnit/HOURS

         (:microsecond :microseconds :micro :micros
          :micro-second :micro-seconds)
         TimeUnit/MICROSECONDS

         (:millisecond :milliseconds :milli :millis
          :milli-second :milli-seconds)
         TimeUnit/MILLISECONDS

         (:nanosecond :nanoseconds :nano :nanos
          :nano-second :nano-seconds)
         TimeUnit/NANOSECONDS

         (:m :min :mins :minute :minutes)
         TimeUnit/MINUTES

         (throw (ex-info "Invalid units: unrecognized time unit"
                         {:units units}))))
     TimeUnit/SECONDS)))


(defn cron-type
  (^CronType []
   CronType/UNIX)

  (^CronType [type]
   (if (some? type)
     (let [normalized (if (or (keyword? type)
                              (symbol? type)
                              (string? type))
                        (keyword (str/lower-case (name type)))
                        type)]
       (case normalized
         (:q :qtz :qrtz :quartz)
         CronType/QUARTZ

         :cron4j
         CronType/CRON4J

         (:unix :bsd :linux :osx)
         CronType/UNIX

         :spring
         CronType/SPRING

         (throw (ex-info "Invalid crontype: unrecognized cron dialect"
                         {:crontype type}))))
     CronType/UNIX)))

(defn millis-to-next-execution
  ([cron-instance]
   (millis-to-next-execution cron-instance (ZonedDateTime/now)))

  ([^Cron cron-instance ^ZonedDateTime execution-time]
   (when-let [duration (-> (ExecutionTime/forCron cron-instance)
                          (.timeToNextExecution execution-time)
                          (.orElse nil))]
     (.toMillis ^java.time.Duration duration))))

(defn next-execution
  ([cron-instance]
   (next-execution cron-instance (ZonedDateTime/now)))

  ([^Cron cron-instance ^ZonedDateTime execution-time]
   (-> (ExecutionTime/forCron cron-instance)
       (.nextExecution execution-time)
       (.orElse nil))))

(defn prev-execution
  ([cron-instance]
   (prev-execution cron-instance (ZonedDateTime/now)))

  ([^Cron cron-instance ^ZonedDateTime execution-time]
   (-> (ExecutionTime/forCron cron-instance)
       (.lastExecution execution-time)
       (.orElse nil))))

(defn next-executions
  ([cron-instance]
   (next-executions cron-instance
                    (next-execution cron-instance)))

  ([cron-instance execution-time]
   (lazy-seq
    (when execution-time
      (cons execution-time
            (next-executions cron-instance
                             (next-execution cron-instance execution-time)))))))

(defn prev-executions
  ([cron-instance]
   (prev-executions cron-instance
                    (prev-execution cron-instance)))

  ([cron-instance execution-time]
   (lazy-seq
    (when execution-time
      (cons execution-time
            (prev-executions cron-instance
                             (prev-execution cron-instance execution-time)))))))
