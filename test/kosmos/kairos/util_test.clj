(ns kosmos.kairos.util-test
  (:require [clojure.test :refer [deftest is testing]]
            [kosmos.kairos.util :as util])
  (:import [com.cronutils.model CronType]
           [java.time ZonedDateTime]
           [java.util.concurrent TimeUnit]))

(deftest test-cron-execution-times
  (let [cron (util/parse-cron (util/cron-type :unix)
                              "*/15 * * * *")
        now (ZonedDateTime/parse "2026-01-01T12:07:30Z")]

    (testing "Next execution"
      (is (= (ZonedDateTime/parse "2026-01-01T12:15:00Z")
             (util/next-execution cron now))))

    (testing "Previous execution"
      (is (= (ZonedDateTime/parse "2026-01-01T12:00:00Z")
             (util/prev-execution cron now))))))

(deftest test-millis-to-next-execution
  (let [cron (util/parse-cron (util/cron-type :unix)
                              "*/15 * * * *")
        now (ZonedDateTime/parse "2026-01-01T12:07:30Z")]

    (is (= 450000
           (util/millis-to-next-execution cron now)))))

(deftest test-cron-execution-sequences
  (let [cron (util/parse-cron (util/cron-type :unix)
                              "*/15 * * * *")
        start (ZonedDateTime/parse "2026-01-01T12:00:00Z")]

    (testing "Forward sequence"
      (is (= (mapv #(ZonedDateTime/parse %)
                   ["2026-01-01T12:00:00Z"
                    "2026-01-01T12:15:00Z"
                    "2026-01-01T12:30:00Z"])
             (take 3 (util/next-executions cron start)))))

    (testing "Backward sequence"
      (is (= (mapv #(ZonedDateTime/parse %)
                   ["2026-01-01T12:00:00Z"
                    "2026-01-01T11:45:00Z"
                    "2026-01-01T11:30:00Z"])
             (take 3 (util/prev-executions cron start)))))))

(deftest test-no-matching-cron-execution
  (let [cron (util/parse-cron (util/cron-type :quartz)
                              "0 0 12 1 1 ? 2025")
        before (ZonedDateTime/parse "2024-01-01T00:00:00Z")
        after  (ZonedDateTime/parse "2026-01-01T00:00:00Z")]

    (testing "No future execution"
      (is (nil? (util/next-execution cron after)))
      (is (nil? (util/millis-to-next-execution cron after))))

    (testing "No previous execution"
      (is (nil? (util/prev-execution cron before))))))

(deftest test-finite-cron-execution-sequences
  (let [cron (util/parse-cron (util/cron-type :quartz)
                             "0 0 12 1 1 ? 2025")
        before (ZonedDateTime/parse "2024-01-01T00:00:00Z")
        after  (ZonedDateTime/parse "2026-01-01T00:00:00Z")
        execution (ZonedDateTime/parse "2025-01-01T12:00:00Z")]

    (testing "Forward sequence terminates"
      (is (= [execution]
             (take 3 (util/next-executions cron execution)))))

    (testing "Backward sequence terminates"
      (is (= [execution]
             (take 3 (util/prev-executions cron execution)))))

    (testing "No future executions"
      (is (nil? (util/next-execution cron after))))

    (testing "No previous executions"
      (is (nil? (util/prev-execution cron before))))))

(deftest test-time-unit-aliases
  (doseq [[expected aliases]
          [[TimeUnit/SECONDS
            [:s :sec :secs :second :seconds]]
           [TimeUnit/MINUTES
            [:m :min :mins :minute :minutes]]
           [TimeUnit/HOURS
            [:h :hr :hrs :hour :hours]]
           [TimeUnit/DAYS
            [:d :day :days :sols]]
           [TimeUnit/MILLISECONDS
            [:millisecond :milliseconds :milli :millis
             :milli-second :milli-seconds]]
           [TimeUnit/MICROSECONDS
            [:microsecond :microseconds :micro :micros
             :micro-second :micro-seconds]]
           [TimeUnit/NANOSECONDS
            [:nanosecond :nanoseconds :nano :nanos
             :nano-second :nano-seconds]]]
          alias aliases]
    (testing (str "Time unit alias: " alias)
      (is (= expected (util/time-unit alias))))))

(deftest test-cron-type-aliases
  (doseq [[expected aliases]
          [[CronType/UNIX   [:unix :bsd :linux :osx]]
           [CronType/QUARTZ [:q :qtz :qrtz :quartz]]
           [CronType/SPRING [:spring]]
           [CronType/CRON4J [:cron4j]]]
          alias aliases]
    (testing (str "Cron type alias: " alias)
      (is (= expected (util/cron-type alias))))))

(deftest test-human-readable
  (doseq [[elapsed expected]
          [[0       "0 ms total []"]
           [123     "123 ms total [123 ms]"]
           [1000    "1000 ms total [1 secs]"]
           [1234    "1234 ms total [1 secs 234 ms]"]
           [60000   "60000 ms total [1 mins]"]
           [3600000 "3600000 ms total [1 hrs]"]
           [3661234 "3661234 ms total [1 hrs 1 mins 1 secs 234 ms]"]]]
    (testing (str "Elapsed milliseconds: " elapsed)
      (is (= expected (util/human-readable elapsed)))))

  (testing "Elapsed time between two timestamps"
    (is (= (util/human-readable 1234)
           (util/human-readable 1000 2234)))))
