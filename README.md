# kosmos-kairos

Kairos is a scheduling component for [Kosmos](https://github.com/pupcus/kosmos). It supports one-shot jobs, repeating fixed-delay jobs, and cron-based jobs using Java's `ScheduledThreadPoolExecutor` and [cron-utils](https://github.com/jmrozanec/cron-utils).

Each scheduler component owns its executor and running-job state. Multiple independent schedulers can coexist in a Kosmos system.

## Installation

Add a Git dependency to your application's `deps.edn`. The following illustrates the intended release tag; substitute the actual commit SHA after tagging the release:

```clojure
{:deps
 {io.github.pupcus/kosmos-kairos
  {:git/url "https://github.com/pupcus/kosmos-kairos.git"
   :git/tag "2026-12-03-R1"
   :git/sha "REPLACE_WITH_RELEASE_SHA"}}}
```

Kairos depends on Kosmos `2026-10-31-R1` and cron-utils `9.2.1`. The consuming application selects its Clojure runtime and logging implementation. Kairos is developed and tested with Clojure `1.12.8`; a minimum supported Clojure version has not been established.

## Usage

Add a scheduler component to your Kosmos configuration. For example:

```clojure
{:scheduler
 {:kosmos/init :kosmos.kairos/SchedulerComponent
  :poolsize 4
  :wait-on-shutdown-secs 5
  :jobs [{:job-fn :my.app.jobs/initialize
          :delay 30
          :units :seconds}

         {:job-fn :my.app.jobs/refresh
          :args [:cache {:force? true}]
          :delay 1
          :interval 3
          :units :minutes}

         {:job-fn :my.app.jobs/hourly-report
          :cron "0 * * * *"}

         {:job-fn :my.app.jobs/poll
          :cron "*/10 * * * * ?"
          :crontype :quartz}]}}
```

Each `:job-fn` identifies a Var resolved through Kosmos. The Var must be bound to a callable value. Optional positional arguments may be supplied through `:args`. For example, in `src/my/app/jobs.clj`:

```clojure
(ns my.app.jobs)

(defn refresh [target options]
  (println "Refreshing" target options))
```

Kairos invokes the function on an executor worker thread. The job's return value is not used. Define the other functions in the example similarly before starting the system.

### Component configuration

| Key | Default | Description |
| --- | --- | --- |
| `:kosmos/init` | — | `:kosmos.kairos/SchedulerComponent` |
| `:jobs` | `nil` | Sequential collection of job maps; omitted, `nil`, or empty means no configured jobs. |
| `:poolsize` | Available JVM processors | Positive integer, at most `Integer/MAX_VALUE`. Controls the maximum number of jobs executing concurrently in this scheduler. |
| `:wait-on-shutdown-secs` | `5` | Nonnegative integer, at most `Long/MAX_VALUE`. Timeout for each shutdown waiting period. |

For pool size and shutdown timeout, an explicit `nil` selects the default.

### Job configuration

| Key | Default | Description |
| --- | --- | --- |
| `:job-fn` | Required | Identifier of a resolvable, bound callable Var. |
| `:args` | `nil` | Optional sequential collection of positional arguments passed to the job function. |
| `:delay` | See below | Initial delay; nonnegative integer. |
| `:interval` | `nil` | Fixed delay between recurring executions; positive integer. |
| `:units` | `:seconds` | Unit for `:delay` and `:interval`. |
| `:cron` | `nil` | Nonempty cron expression. Mutually exclusive with delay and interval. |
| `:crontype` | `:unix` | Cron dialect. |

Delay and interval values must fit within Java's signed `long` range. A `nil` delay, interval, or cron expression is treated as absent. An omitted or `nil` time unit or cron dialect selects its default. Unrecognized explicit units and dialects are rejected.

All configured jobs are prepared before the executor is created. Preparation resolves function Vars, validates scheduling parameters, normalizes time units, parses cron expressions, and rejects cron schedules with no future matching execution. Arguments must be a sequential collection or `nil`. Omitted, empty, or `nil` arguments result in a zero-argument invocation. Arguments are passed positionally using `apply`. Callable validation does not verify function arity; the job function must accept the configured arguments.

### One-shot jobs

```clojure
{:job-fn :my.app.jobs/initialize
 :delay 30
 :units :seconds}
```

The job executes once after the specified delay. If neither a delay, interval, nor cron expression is supplied, the job is eligible for immediate execution.

### Fixed-delay jobs

```clojure
{:job-fn :my.app.jobs/refresh
 :args [:cache {:force? true}]
 :delay 1
 :interval 3
 :units :minutes}
```

The first execution occurs after the initial delay. Subsequent executions are scheduled with a fixed delay measured from completion of the preceding execution, not from its start. If `:delay` is omitted or `nil`, the interval is also used as the initial delay.

### Cron jobs

```clojure
{:job-fn :my.app.jobs/hourly-report
 :cron "0 * * * *"}
```

The default dialect is Unix. Supported dialects include:

| Dialect | Example | Meaning |
| --- | --- | --- |
| `:unix` | `*/15 * * * *` | Every 15 minutes |
| `:quartz` | `*/10 * * * * ?` | Every 10 seconds |
| `:spring` | `*/20 * * * * *` | Every 20 seconds |
| `:cron4j` | `*/5 * * * *` | Every 5 minutes |

Cron calculations use the JVM's default time zone and cron-utils' calendar semantics. There is currently no per-job time-zone setting. Cron execution times are calculated at millisecond resolution.

The next occurrence is calculated after the current invocation finishes. Occurrences missed while a job is executing are not replayed. If a finite cron schedule has no further occurrence, Kairos logs its exhaustion and stops scheduling that job.

### Time-unit aliases

| Unit | Accepted aliases |
| --- | --- |
| Seconds | `:s`, `:sec`, `:secs`, `:second`, `:seconds` |
| Minutes | `:m`, `:min`, `:mins`, `:minute`, `:minutes` |
| Hours | `:h`, `:hr`, `:hrs`, `:hour`, `:hours` |
| Days | `:d`, `:day`, `:days`, `:sols` |
| Milliseconds | `:millisecond`, `:milliseconds`, `:milli`, `:millis`, `:milli-second`, `:milli-seconds` |
| Microseconds | `:microsecond`, `:microseconds`, `:micro`, `:micros`, `:micro-second`, `:micro-seconds` |
| Nanoseconds | `:nanosecond`, `:nanoseconds`, `:nano`, `:nanos`, `:nano-second`, `:nano-seconds` |

Cron dialect aliases are `:unix`, `:bsd`, `:linux`, `:osx`; `:quartz`, `:q`, `:qtz`, `:qrtz`; `:spring`; and `:cron4j`. Both unit and dialect names may also be supplied as strings or symbols and are normalized without regard to case.

## Execution semantics

### Concurrency

Executions of the same configured recurring job do not overlap. Different configured jobs may run concurrently, subject to available executor threads. Separate job definitions referencing the same function are independent and may execute concurrently.

Jobs waiting for their scheduled execution do not require dedicated threads. If all workers are busy, eligible jobs may execute late. Kairos does not provide real-time execution guarantees.

### Exceptions

- Ordinary `Exception` instances thrown by job functions are logged. Interval and cron recurrence continues when another execution can be scheduled.
- `InterruptedException` is logged, the worker's interrupted status is restored, and that recurrence terminates.
- JVM `Error` instances propagate out of the job runner and terminate recurrence.

Running-job tracking is cleaned up in a `finally` block. Job failures are not automatically retried outside the normal recurrence schedule.

### Lifecycle

Starting a component that already owns an executor returns it unchanged. Stopping a component without an executor is also a no-op.

On shutdown, Kairos stops accepting work and prevents pending delayed jobs and future periodic executions from starting. It waits up to `:wait-on-shutdown-secs` for termination. If necessary, it requests forced shutdown by interrupting workers and waits for the same duration again. The two waiting periods therefore total at most twice the configured timeout, apart from other shutdown overhead.

Interruption is cooperative: jobs that ignore interrupts may continue executing. If termination cannot be confirmed after forced shutdown, Kairos retains the executor and running-job state. If the shutdown caller is interrupted, Kairos requests forced shutdown, restores the caller's interrupt status, and retains those resources as well. Call `stop` again to complete cleanup after termination. A component that still retains its executor will not allocate another one on `start`.

If activation fails during startup, Kairos requests immediate executor shutdown and propagates the failure. This is not a rollback of side effects from jobs that have already executed.

### Runtime introspection

A started component contains `:scheduler`, its `ScheduledThreadPoolExecutor`, and `:running-jobs`, an Atom containing a map of currently executing job identifiers to prepared job maps. For example, given a started component `scheduler-component`:

```clojure
@(:running-jobs scheduler-component)
```

This is a snapshot of active executions, not a registry of all scheduled jobs or a history of completed executions. These runtime resources are instance-local and are removed on confirmed normal shutdown or confirmed termination after a shutdown retry.

## Cron utilities

The `kosmos.kairos.util` namespace also exposes independent cron calculations:

```clojure
(require '[kosmos.kairos.util :as util])
(import '[java.time ZonedDateTime])

(def cron (util/parse-cron (util/cron-type :unix)
                           "*/15 * * * *"))
(def reference (ZonedDateTime/parse "2026-01-01T12:07:30Z"))

(util/next-execution cron reference)
;; 2026-01-01T12:15Z

(util/prev-execution cron reference)
;; 2026-01-01T12:00Z

(util/millis-to-next-execution cron reference)
;; 450000

(take 3 (util/next-executions cron
                              (util/next-execution cron reference)))
```

`next-execution`, `prev-execution`, and `millis-to-next-execution` accept an optional explicit `ZonedDateTime` reference. Without it, they use the current time. They return `nil` when no matching execution exists.

`next-executions` and `prev-executions` produce lazy sequences that terminate when no further match exists. With an explicit starting time, the sequence includes that time as its first element; supply a matching occurrence if that is what you intend.

Other helpers include `time-unit`, `cron-type`, and `human-readable` (elapsed milliseconds, or start and stop timestamps in milliseconds).

## Development

The project uses the Clojure CLI and Kaocha. The `:clojure` alias selects the development and testing runtime independently of the library's runtime dependencies.

```sh
make dev    # Start the development nREPL
make test   # Run the test suite
make lint   # Run clj-kondo
make check  # Run lint and tests
make clean  # Remove generated build and classpath-cache files
```

The development target uses the user-level `:overrides` alias for local overrides. The lint target uses a user-level `:clj-kondo` alias. Tests are configured in `kaocha.edn`.

Run an individual test namespace with:

```sh
clojure -M:clojure:test -m kaocha.runner \
    --config-file kaocha.edn \
    --focus kosmos.kairos.util-test
```

Some tests deliberately throw exceptions to verify logging, recovery, and shutdown behavior. Expected exception logs do not indicate test failure; consult Kaocha's final result.

## Building and releasing

The Makefile uses a user-level `:build` alias providing `io.github.clojure/tools.build` and the `build` default namespace. The `version` target requires the `next-version` utility.

```sh
make version  # Generate .version for the intended release
make build    # Build target/kosmos-kairos-<version>.jar
```

The JAR contains Clojure source and resources (if present). It is a thin library JAR, not an executable uberjar, and does not contain dependency JARs or Maven POM metadata. Git-based dependencies are the primary distribution mechanism; consumers of the standalone JAR must provide its dependencies separately.

After verification and committing the release changes, `make tag` creates an annotated Git tag using `.version`. Push the release commit and tag to the remote repository as appropriate. The JAR can optionally be attached to a GitHub release.

## License

Kosmos is distributed under the [Eclipse Public License 1.0](https://opensource.org/licenses/EPL-1.0), the same license as identified in the original project README. See [LICENSE](LICENSE).
