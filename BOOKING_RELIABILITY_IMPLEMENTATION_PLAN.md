# Booking Reliability Implementation Plan

This document is the complete implementation specification. Follow it in order. Do not substitute a different architecture, skip tests, or broaden the scope without asking the user.

## 1. Mission

Make scheduled booking runs more likely to win the release-time race while keeping cart and checkout operations safe.

The implementation must:

- Start authentication before the expected booking window and always complete authentication before availability polling. Actual completion before Better's release boundary is an operational observation, not an absolute guarantee under arbitrary network failure.
- Keep the existing early schedule and use pre-opening requests to warm the HTTP connection.
- Poll through the opening boundary instead of failing on the expected pre-opening response.
- Detect availability within at most one 500 ms polling interval after a normal pre-open `422` or successful non-bookable response changes to a successful bookable response, excluding network latency. Rate limiting, safe-request retries, and an already in-flight request can extend this.
- Try alternative courts immediately when another customer takes the first court.
- Try lower-priority acceptable times when all courts at a preferred time are gone.
- Make at most one successful booking per strategy run.
- Checkout exactly once, and only after a confirmed cart-add success.
- Never blindly retry an ambiguous cart-add or checkout POST.
- Record enough timing and HTTP information to distinguish local clock skew, scheduler delay, Better API latency, and genuine race loss.
- Preserve dry-run mode as the default.

## 2. Fixed Behavioral Decisions

These decisions are requirements, not suggestions.

- The booking timezone is `Europe/London` everywhere.
- Change the checked schedule to `21:59:00` on Tuesday. The full minute is intentional headroom for login, an empty-cart preflight check, connection warming, and transient API latency. The operator must make the same change to the schedule persisted on the production PVC because root `schedules.json` is not deployed there.
- The default opening poll interval is `500ms`.
- The default overall opening retry window is `2m`, measured after the live empty-cart preflight check and immediately before the first availability request.
- Use monotonic elapsed time from `System.nanoTime()` for retry deadlines.
- Tuesday time priority remains exactly `19:00`, `19:40`, `20:20`, `21:00`.
- Monday continues to target only `21:00`.
- Saturday continues to target only `09:00`.
- One run books at most one time slot. Do not book every candidate returned by a strategy.
- Court priority is exactly Court 2, Court 3, Court 4, Court 5, Court 1, then any unrecognized courts in Better's original response order.
- Only courts with `action_to_show.status == "BOOK"`, `spaces > 0`, a non-null ID, and a non-null location are candidates.
- A generic HTTP `404`, `409`, or `410` from cart-add is fatal because an HTTP status alone does not prove the first POST had no effect.
- A possible application-level race loss is recognized only when cart-add receives HTTP `2xx`, parses a Better application response with null `data`, a non-blank error message, and an embedded status of `404`, `409`, or `410`. Convert only that exact response shape to `CourtUnavailableException`.
- Before fallback after `CourtUnavailableException`, fetch the cart. Continue to another court only if the cart is still definitely empty. A non-empty or malformed reconciliation cart aborts fallback.
- HTTP `422` from availability before opening is expected and retryable until the overall deadline.
- Successful availability responses with none of the strategy's desired slots currently bookable are retryable until the overall deadline.
- Availability HTTP `429` and `5xx` responses and transport timeouts are transient and retryable until the overall deadline.
- Other availability `4xx` responses are fatal.
- Cart-add and checkout POSTs receive exactly one network send per invocation. A transport failure is ambiguous and must abort the run rather than trying another court.
- Checkout failure must abort the run. Never try another court after a cart-add success.
- Every confirmed run must verify that the cart is empty before availability polling. After cart-add it must require exactly one cart item matching the selected court before checkout.
- Do not use Better's `Date` response header to alter scheduling automatically. Measure and log clock offset only.
- Do not prefetch or reuse occurrence IDs across runs. Their stability has not been established.

## 3. Explicit Non-Goals

Do not implement these items in this change:

- Do not set `booking.confirm=true` in source control.
- Do not change the user's preferred booking times.
- Do not add multiple bookings per run.
- Do not add parallel cart requests. Alternatives must be attempted serially to avoid duplicate reservations.
- Do not retry cart-add or checkout after a timeout, connection reset, or other ambiguous transport failure.
- Do not create a distributed lock. The Kubernetes deployment will be changed to prevent overlapping pods, and an in-process lock will prevent overlapping runs in one process.
- Do not infer or hard-code Better's exact server release timestamp beyond using the existing early cron schedule and response-driven polling.
- Do not add a database, message queue, Resilience4j, or another dependency for retries.
- Do not perform unrelated UI redesign or architecture cleanup.

## 4. Baseline and Worktree Safety

1. Read `CLAUDE.md` and this document fully before editing.
2. Run `git status --short` and record existing changes.
3. Do not revert, overwrite, stage, or reformat unrelated user changes.
4. Fix the known WireMock test base URL mismatch described below before running the potentially minute-long broken baseline.
5. Run `mvn test` once after that test-only correction and before changing production code. Record any remaining baseline failures.
6. Do not commit or push unless the user separately requests it.

Fix the current WireMock base URL mismatch in `src/test/java/domloge/courtbooker/BetterApiClientTest.java`:

- Change each test constructor base URL from `http://localhost:<port>/api` to `http://localhost:<port>`.
- Keep the existing stub paths unchanged.
- This includes `createClient()` and every direct `new BetterApiClient(...)` call.
- Run `mvn -Dtest=BetterApiClientTest test` after this correction.
- Do not hide baseline failures by disabling tests or increasing test timeouts.

## 5. Add Typed Exceptions

Add `src/main/java/domloge/courtbooker/BetterApiException.java`.

The class must:

- Extend `Exception`.
- Store `operation`, `statusCode`, and `responseBody`.
- Build a safe exception message containing the operation and status code, but not the full response body.
- Expose getters named `getOperation()`, `getStatusCode()`, and `getResponseBody()`.
- Expose `boolean hasStatus(int... statuses)` for concise classification.
- Never include authorization headers, credentials, or tokens.

Add `src/main/java/domloge/courtbooker/BookingUnavailableException.java`.

The class must:

- Extend `Exception`.
- Have a constructor accepting a message.
- Represent a run whose overall opening timeout expired after repeated availability polling and alternative exhaustion without adding an item to the cart. Exhausting one fetched candidate set while time remains is not terminal.

Add `src/main/java/domloge/courtbooker/CourtUnavailableException.java`.

The class must:

- Extend `Exception`.
- Store the embedded Better application status and a safe message.
- Be created only by `BetterApiClient.addToCart(...)` after an HTTP `2xx` response has the exact unavailable shape defined in section 2: null `data`, non-blank `message`, and embedded status `404`, `409`, or `410`.
- Never be created from a generic HTTP error, transport failure, timeout, malformed body, authentication response, or server error.
- Be the only exception that can begin fallback reconciliation. `BookingFlow` may send cart-add for another court only after catching this exception and then proving with a fresh cart GET that the cart remains empty.

Do not use message substring matching to classify API failures after these classes exist.

## 6. Refactor BetterApiClient HTTP Semantics

Modify `src/main/java/domloge/courtbooker/BetterApiClient.java`.

### 6.1 Preserve constructors and add testable timing

Keep these existing constructors source-compatible:

```java
public BetterApiClient()
public BetterApiClient(String baseUrl)
public BetterApiClient(String baseUrl, int maxRetries)
```

Add a package-private constructor that tests can use to provide:

```java
BetterApiClient(
    String baseUrl,
    int maxRetries,
    Duration connectTimeout,
    Duration requestTimeout,
    Duration retryDelay
)
```

Use these production defaults:

- Maximum attempts for safe/idempotent requests: `3`, including the initial attempt.
- Connect timeout: `3s`.
- Per-request timeout: `5s`.
- Delay between safe retries: `250ms`.

Validate `maxRetries >= 1`, connect timeout is greater than zero, request timeout is greater than zero, and retry delay is zero or greater. Only retry delay may be zero for tests.

Build the client with `HttpClient.newBuilder().connectTimeout(connectTimeout).build()`.

Add `.timeout(requestTimeout)` to every `HttpRequest`.

### 6.2 Centralize sending and status handling

Create private helpers rather than retaining six slightly different retry loops.

The send helper must accept:

- The request.
- A safe operation name such as `login`, `availability`, `slots`, `cart-add`, `cart-get`, or `checkout`.
- Whether the operation is safe to retry.

Safe-to-retry operations are:

- Login.
- Availability GET.
- Slots GET.
- Cart GET.

Never-retry operations are:

- Cart-add POST.
- Checkout POST.

For safe operations, retry only these conditions up to the configured maximum attempts:

- `IOException`, including `HttpTimeoutException`.
- HTTP `429`.
- HTTP `500` through `599`.

Do not retry these conditions inside the client:

- HTTP `422`.
- Other HTTP `4xx` responses.
- JSON deserialization errors.
- Validation errors in a successfully parsed response.
- `InterruptedException`.

When interrupted, restore the interrupted flag with `Thread.currentThread().interrupt()` and propagate the failure immediately.

For HTTP `429`, honor an integer-seconds `Retry-After` header when present, but cap that delay at `1s`. Use the configured retry delay if the header is missing or invalid.

After the final safe attempt, return the response to the status validator or propagate the final transport exception. Do not add another sleep after the final attempt.

Create one status validator used by all endpoint methods:

- Accept only HTTP `200` through `299`.
- Throw `BetterApiException` for every other status.
- Preserve the response body in the exception field for diagnosis.
- Do not put the body into normal exception messages or info logs.

### 6.3 Correct endpoint behavior

Apply the following exact behavior:

- `login`: send safely, validate HTTP status, deserialize, require `status == "success"`, a non-blank token, and a non-null user. Do not retain an old token after a failed login. A non-success body is an exception, not a nominal successful return.
- `getAvailability`: send safely, validate status, deserialize, and require non-null `data`. Remove the special hard-coded 422 message and all message-based logic.
- `getSlots`: send safely, validate status, deserialize, and require non-null `data`.
- `addToCart`: send exactly once and validate HTTP status before deserializing. Any non-`2xx` HTTP response throws `BetterApiException` and is never considered safe fallback. For HTTP `2xx`, deserialize and inspect the application body. Success requires non-null `data`, a null/blank `message`, and no embedded error status. The exact combination of null `data`, non-blank `message`, and embedded status `404`, `409`, or `410` throws `CourtUnavailableException`. Every other body error throws `BetterApiException` and is fatal to fallback.
- `getCart`: send safely, validate status, deserialize, and require non-null `data`.
- `completeCheckout`: send exactly once, validate status, deserialize, and require a positive `complete_order_id`.

Do not silently accept parseable error JSON as a successful endpoint response.

Change the high-level checkout method signature to:

```java
checkout(String expectedBenefit, int expectedRawPrice, CourtSlot expectedCourt, RunLog log)
```

Extend `CartItem` deserialization to include the real API's `cartable_resource` object. Add minimal nested records for the fields needed to validate identity: cartable resource location, date, starts-at, and ends-at. Reuse existing `Location`, `SlotDate`, and `TimeFormat` records where their JSON shape matches. Keep unknown fields ignored as today.

Change `CartDetails.item_count` from primitive `int` to nullable `Integer`. Missing count data must be distinguishable from a real zero; never let Jackson's primitive default make a malformed cart look empty.

Before checkout POST, it must require all of these invariants:

- `item_count == 1`.
- `items` is non-null and has exactly one element.
- `cartable_resource` is non-null.
- Cart resource location ID equals `expectedCourt.location().id()`.
- Cart resource date raw value equals `expectedCourt.date().raw()`.
- Cart resource start time equals `expectedCourt.starts_at().format_24_hour()`.
- Cart resource end time equals `expectedCourt.ends_at().format_24_hour()`.
- The one item's applied benefit equals `expectedBenefit`.
- The one item's raw price equals `expectedRawPrice`.
- `itemHash` is non-null and non-blank.

If any invariant fails, throw before checkout POST. Do not log the item hash.

### 6.4 Remove sensitive logging

Delete logging of:

- Login JSON payloads.
- Login response bodies.
- Authorization tokens.
- Full response bodies from normal request logging.

Cart-add payload logging may remain only if it contains no credentials or tokens, but it is not required and should preferably be removed. Checkout payload logging is prohibited because that payload contains the cart item hash.

### 6.5 Add request timing and server-clock observations

For every network attempt, log one structured line containing:

- Operation name.
- Attempt number.
- HTTP status when a response exists.
- Elapsed milliseconds measured with `System.nanoTime()`.
- Estimated Better server clock offset in milliseconds when a valid HTTP `Date` header exists.

Estimate offset using the midpoint between local request start and local response receipt:

```text
local midpoint = request-start instant + elapsed / 2
offset = server Date instant - local midpoint
```

Parse the header with `DateTimeFormatter.RFC_1123_DATE_TIME`. Header parsing failure must never fail a booking request. Log timing at `INFO` during a booking run and invalid/missing Date details at `DEBUG` at most.

Remember that HTTP `Date` usually has one-second precision. The value is diagnostic, not authoritative clock synchronization.

## 7. Change Strategies to Return Ordered Candidates

Modify `src/main/java/domloge/courtbooker/BookingStrategy.java`.

Rename:

```java
selectSlots(...)
```

to:

```java
selectCandidateSlots(...)
```

The method's contract must state that it returns every currently bookable acceptable time in priority order. It does not mean that every returned slot should be booked.

Keep `getBookableSlot(...)` and its `BOOK` plus positive-space checks.

Add `isBookableSlot(...)` as the shared null-safe predicate used by both candidate selection and duplicate merging.

Add a shared constant:

```java
ZoneId BOOKING_ZONE = ZoneId.of("Europe/London");
```

Update all three strategies:

- Use `LocalDate.now(BOOKING_ZONE)` for target-date calculation.
- Tuesday must collect every currently bookable slot from `19:00`, `19:40`, `20:20`, `21:00` in that exact order.
- Monday must return the bookable `21:00` slot or an empty list.
- Saturday must return the bookable `09:00` slot or an empty list.
- Remove unused venue and activity fields from Monday and Saturday. Those fields currently serve no purpose.

When `BookingFlow` receives duplicate availability entries for the same start time, the map merge must retain the first bookable duplicate in preference to an earlier non-bookable duplicate. If both are bookable or both are non-bookable, retain the first. Add a unit test where the first `19:00` entry is full and the second is bookable.

Do not change `TemporalAdjusters.next(...)` behavior in this task.

## 8. Replace BookingFlow With an Opening-Aware State Machine

Modify `src/main/java/domloge/courtbooker/BookingFlow.java`.

### 8.1 Make timing configurable and testable

Use constructor injection for:

- `booking.venue`, default `basingstoke-sports-centre`.
- `booking.activity`, default `badminton-40min`.
- `booking.opening.poll-interval`, default `500ms`.
- `booking.opening.retry-window`, default `2m`.

The public production constructor must be annotated `@Autowired` and receive the four configuration values with `@Value`. This removes Spring constructor-selection ambiguity after the package-private test constructor is added.

Add a package-private constructor for unit tests that additionally accepts:

- A `LongSupplier` used for monotonic nanoseconds.
- A small package-private or nested `Sleeper` functional interface accepting a `Duration` and allowing `InterruptedException`.

The production constructor must delegate to the package-private constructor using `System::nanoTime` and `Thread.sleep(duration.toMillis())`.

Validate that the poll interval is at least `1ms` because production sleep converts it to milliseconds, and that the retry window is not shorter than the poll interval.

### 8.2 Remove swallowed failures

Change `execute(...)` to declare `throws Exception`.

Remove the broad outer `try/catch` that currently calls `log.fail(...)` and then returns. Let failures propagate to `BookingController`, which owns final run status.

An inability to book after the retry window must throw `BookingUnavailableException`. It must not return an empty list and be marked completed.

### 8.3 Verify the live cart, then use one overall monotonic timeout

For confirmed runs only, call `client.getCart()` before starting the opening timeout or fetching availability.

Require non-null `item_count == 0` and a non-null empty `items` list. Null/missing count, null items, disagreement between count and list, or any existing item is unsafe and must abort immediately. Use a safe error explaining whether the cart is occupied or malformed. Do not automatically delete or checkout stale cart contents.

Dry-run mode must not perform this cart request.

Immediately after the confirmed-run cart preflight, or immediately on entry for dry-run mode:

```text
startedNanos = nanoTime.getAsLong()
timeoutNanos = retryWindow.toNanos()
```

Use elapsed subtraction for all timeout checks:

```text
elapsedNanos = nanoTime.getAsLong() - startedNanos
expired = elapsedNanos >= timeoutNanos
remainingNanos = timeoutNanos - elapsedNanos
```

Java signed subtraction is the required `System.nanoTime()` wraparound-safe pattern as long as the timeout is below `2^63` nanoseconds. Validate that condition. Do not calculate or saturate an absolute deadline.

Use this same timeout for opening polling and post-conflict refreshes. Do not reset the two-minute window after each failed court.

The timeout prevents starting new work after expiry. One already in-flight HTTP request may complete after the nominal two-minute point because it has its own bounded request timeout. State this qualification in documentation and logs.

### 8.4 Await candidate times

Replace `fetchAvailabilityWithRetry` with behavior based on typed status and selected candidates.

Each availability attempt must:

1. Call `client.getAvailability(...)`.
2. Build the map keyed by `starts_at().format_24_hour()`, using the duplicate merge rule from section 7 so a bookable duplicate wins over an earlier non-bookable duplicate.
3. Call `strategy.selectCandidateSlots(...)`.
4. Return immediately when at least one candidate exists.
5. Treat a successful response with no candidates as `desired slots not bookable yet` and continue until the deadline.

Retry until the shared deadline for:

- `BetterApiException` status `422`.
- `BetterApiException` status `429`.
- `BetterApiException` status `500` through `599`.
- `IOException`, including HTTP timeout.
- A successful availability response with no desired bookable slots.

Propagate all other exceptions immediately.

Before sleeping, recompute remaining monotonic time and sleep for `min(pollInterval, remaining)`. Never deliberately sleep beyond the timeout.

If interrupted, restore the interrupted flag and propagate immediately.

At expiry, throw `BookingUnavailableException` with a message containing the target date, attempt count, and final safe reason. Do not include an entire API response body.

Avoid flooding `RunLog`:

- Log the first waiting attempt.
- Log every tenth waiting attempt.
- Log the successful attempt number and elapsed milliseconds.
- Rely on `BetterApiClient` logs for every HTTP request's detailed timing.

### 8.5 Produce ordered court candidates

Replace `pickCourt(...)` with a method returning all bookable courts in priority order.

Use a case-insensitive pattern equivalent to:

```regex
\bcourt\s*(\d+)\b
```

Assign ranks exactly as follows:

```text
Court 2 -> 0
Court 3 -> 1
Court 4 -> 2
Court 5 -> 3
Court 1 -> 4
Anything else -> 5
```

Use a stable sort by rank so unrecognized courts preserve Better's response order. Do not use `name.contains("1")`; it incorrectly treats Court 10 as Court 1.

Filter before sorting. A candidate needs:

- Non-null `action_to_show`.
- Status exactly `BOOK`.
- Positive `spaces`.
- Non-null/non-blank occurrence ID.
- Non-null location.

Before a live cart-add POST, additionally require all identity fields needed for safe post-add verification: non-blank location ID, non-null date with non-blank raw date, non-null starts-at with non-blank 24-hour time, and non-null ends-at with non-blank 24-hour time. If any is missing, abort before cart-add. Dry-run may display a candidate without this stricter live identity check because it performs no side effect.

### 8.6 Attempt alternatives serially

The live booking state machine must follow this exact sequence:

1. Await ordered candidate times.
2. For each candidate time in strategy order, call `getSlots(...)` once.
3. Build all ordered court candidates for that time.
4. Skip occurrence IDs already recorded as definite race losses in this run.
5. Call `addToCart(...)` for the first remaining court.
6. On cart-add success, add exactly one `BookingResult`, immediately call checkout once, and return the one-element result list.
7. On `CourtUnavailableException`, immediately call `getCart()` to reconcile the result. Continue only when `item_count` is non-null and zero and `items` is non-null and empty. Record that occurrence ID as a confirmed no-effect race loss and try the next court without sleeping. If the cart is non-empty, missing fields, inconsistent, malformed, or cannot be fetched, abort rather than sending another cart POST.
8. On any other cart-add failure, abort the run immediately.
9. If every court at a time is unavailable, continue immediately to the next candidate time.
10. If all candidate times are exhausted without success and time remains, sleep at most one poll interval, refetch availability, and repeat with fresh composite keys and court occurrence IDs.
11. If the shared timeout expires, throw `BookingUnavailableException`.

If `getSlots(...)` returns HTTP `404`, `409`, or `410`, treat that GET result as a stale candidate and continue immediately to the next candidate time. If slots returns `429` or `5xx`, do not send further slots/cart requests in that cycle; sleep at most one poll interval and restart from fresh availability if time remains. Every other slots error is fatal.

Track definite lost occurrence IDs for the whole run. Never send cart-add for the same known-lost ID twice.

Check timeout expiry before starting each availability GET, slots GET, and cart-add POST. If it expires while iterating already-fetched alternatives, do not start another request. A checkout following an already successful cart-add is allowed and required even when the opening timeout has just expired.

Exhausting candidates never terminates early while time remains. It always transitions to one bounded sleep followed by fresh availability. There is no optional or implementation-defined transition.

### 8.7 Preserve safe checkout behavior

Call `client.checkout("Daily Racquets", 0, selectedCourt, log)` only after a validated cart-add success.

Do not try another court if checkout fails. At that point the cart-add may already hold the booking.

Do not alter benefit or price expectations in this task. Their correctness is a separate API-contract question.

### 8.8 Dry-run behavior

Dry-run mode must still exercise opening polling, availability selection, slots lookup, court filtering, and ordering.

Dry-run mode must:

- Select only the first court from the highest-priority candidate time that has a court.
- Return exactly one `BookingResult` with a null cart response.
- Never call cart-add, cart-get, or checkout.
- Throw `BookingUnavailableException` when the shared timeout expires if no candidate court exists.
- Clearly log `DRY RUN` and the selected time, court, and target date.

## 9. Correct Run Status and Prevent Overlap

### 9.1 RunLog

Modify `src/main/java/domloge/courtbooker/RunLog.java`.

Make `complete()` change status to `COMPLETED` only when current status is `RUNNING`. It must never overwrite `FAILED`.

Make `fail(...)` idempotent enough that a second failure does not convert status back or erase the first failure. Appending a second safe message is acceptable, but do not duplicate the same reason.

Make all status and `StringBuilder` access thread-safe because booking threads write while SSE threads read. The simplest required implementation is to synchronize `append`, `appendf`, `complete`, `fail`, `getStatus`, `getLines`, `getLinesSince`, and `toString` on the `RunLog` instance. Avoid calling one synchronized public method from another in a way that produces inconsistent snapshots; Java intrinsic locks are reentrant, but each read should still derive from one snapshot.

### 9.2 BookingController

Modify `src/main/java/domloge/courtbooker/BookingController.java`.

Add one fair permit shared by manual and scheduled executions:

```java
private final Semaphore bookingPermit = new Semaphore(1, true);
```

Acquire the permit before a manual run is submitted to the existing single-thread executor. This is required because checking inside that executor would allow a second manual request to sit in the queue and run late after the first releases its permit.

- `executeRun(...)` must create and store its `RunLog`, call `tryAcquire()` on the HTTP request thread, and either submit an acquired-run worker or immediately mark the run failed.
- `executeRunSync(...)` must create its `RunLog`, call `tryAcquire()`, and either execute synchronously or immediately mark the run failed.
- If acquisition fails, use the exact safe reason `Another booking run is already active` and send that run's webhook normally.
- If acquisition succeeds and submission succeeds, release the permit in the acquired worker's `finally` block after booking work and status updates, but before webhook network I/O.
- If executor submission throws or rejects the task, mark the run failed, release the already-acquired permit on the submitting thread, and then notify. No worker exists to release it in this case.
- Never release a permit that invocation did not acquire.
- Ensure webhook notification happens exactly once on every path, including immediate rejection and executor submission failure.
- Webhook latency or failure must never hold the booking permit and block a future run.

Keep login at the start of the permitted run. With the schedule firing at `21:59:00`, this authenticates before opening under normal API latency.

Only call `log.complete()` after `bookingFlow.execute(...)` returns normally and while the status is still `RUNNING`.

When any exception escapes the flow:

- Log the stack trace through SLF4J.
- Mark the run failed with a safe concise message.
- Do not expose credentials, tokens, or complete response bodies to the UI or webhook.

Log these run-level observations at `INFO`:

- Strategy name.
- Whether this is confirm or dry-run mode.
- Start instant in UTC.
- Completion status.
- Total elapsed milliseconds from `System.nanoTime()`.

Do not log username, password, token, or webhook URL.

When rendering successful results into `RunLog`, include only time, court name, and a success/dry-run marker. Do not append `CartResponse.toString()`, cart details, API response bodies, or item hashes because `RunLog` is exposed to the UI and webhook.

## 10. Timezone Consistency

The scheduler already uses `Europe/London`. Keep that behavior.

Modify `src/main/java/domloge/courtbooker/ScheduleController.java` so next-run preview uses `Europe/London` explicitly rather than the JVM default timezone.

Use `BookingStrategy.BOOKING_ZONE` or an equivalent single shared constant. Do not create multiple differently spelled timezone strings.

Return the preview with an explicit zone or offset, for example `2026-07-28 21:59:00 Europe/London`, so BST cannot be mistaken for UTC.

Use UTC `Instant` values for new machine timing logs and `Europe/London` for booking-calendar calculations and human schedule display. Do not migrate the existing persisted `LocalDateTime` schedule/history JSON fields in this task; that would require a persisted-data compatibility decision.

Modify `src/main/java/domloge/courtbooker/ScheduleService.java` to measure scheduler callback delay rather than only logging callback time.

Wrap the existing `CronTrigger` in a small observing `Trigger`:

```text
observing trigger nextExecution(context):
    next = cronTrigger.nextExecution(context)
    expectedExecution.set(next)
    return next
```

Capture one `AtomicReference<Instant>` per registered schedule in the task lambda. At callback entry, read the expected instant before the scheduler computes the following execution. Pass it to `runSchedule(...)` or log it there.

At callback entry log:

- Schedule ID and strategy.
- Expected execution as UTC `Instant`.
- Actual callback entry as UTC `Instant`.
- Non-negative callback delay in milliseconds.

If the expected instant is unexpectedly null, log actual time and `schedulerDelayMs=unknown`; do not fail the booking. Add a focused test around the observing trigger or extracted delay helper.

## 11. Configuration Changes

Add these documented defaults to `src/main/resources/application.properties`:

```properties
# Safety default. Override only in the intentional live deployment.
booking.confirm=false

# Opening-window polling. Scheduled runs should start before booking release.
booking.opening.poll-interval=500ms
booking.opening.retry-window=2m
```

Add the same values to the ConfigMap section in `k8s/deployment.yaml`.

Keep this value unchanged:

```properties
booking.confirm=false
```

Do not enable live booking during implementation or automated testing.

The live value must be an explicit deployment decision after dry-run validation.

Change root `schedules.json` from `45 59 21 * * TUE` to `0 59 21 * * TUE`. Document that this repository file does not update the production PVC automatically; the operator must edit/recreate the persisted schedule through the application or API.

## 12. Kubernetes Single-Process Guarantee

The current rolling deployment can temporarily run two pods because it uses `maxSurge: 1`. The in-process lock cannot coordinate those pods.

Modify `k8s/deployment.yaml`:

- Keep `replicas: 1`.
- Change the deployment strategy to `type: Recreate`.
- Remove the `rollingUpdate`, `maxSurge`, and `maxUnavailable` fields.
- Document that deployments must not be performed during the booking window.

The brief deployment downtime is preferable to two pods racing against the same account and cart.

## 13. Required Tests

Follow the repository naming rule: test files are `[SOURCE_FILE_NAME]Test.java`, and methods use `[method]_[conditions]_[expected outcome]`.

Use JUnit 5, Mockito from `spring-boot-starter-test`, and the existing WireMock dependency. Do not add another test framework.

### 13.1 BetterApiClientTest

Update existing assertions to reflect typed non-success exceptions.

Add at least these tests:

```text
login_http401_throwsBetterApiExceptionAndClearsToken
getAvailability_http422_throwsTypedExceptionWithoutGenericRetries
getAvailability_http500_retriesSafeRequestThenSucceeds
getAvailability_delayedResponse_exceedsRequestTimeout
getSlots_http409_throwsBetterApiException
getSlots_delayedResponse_exceedsRequestTimeout
addToCart_http409_throwsFatalBetterApiExceptionWithoutRetry
addToCart_embedded404WithUnavailableShape_throwsCourtUnavailableException
addToCart_embedded404WithData_doesNotPermitFallback
addToCart_transportFailure_sendsPostExactlyOnce
getCart_http500_retriesSafeRequest
completeCheckout_transportFailure_sendsPostExactlyOnce
checkout_multipleItemsPresent_doesNotSendCheckoutPost
checkout_cartResourceDoesNotMatchSelectedCourt_doesNotSendCheckoutPost
checkout_cartResourceMatchesLocationDateAndTime_sendsCheckoutPost
getCart_itemCountMissing_preservesNullInsteadOfAssumingZero
```

Use WireMock scenario/state support for fail-then-succeed responses.

Build checkout test responses from the sanitized real structure in root `CART_EXAMPLE_RESPONSE.json`, not the older reduced inline response shape. Build selected-court fixtures from `SLOTS_RESPONSE.json`. Assertions must compare location ID, raw date, start time, and end time rather than display names.

Use the package-private client constructor with short timeouts and zero or very short retry delay. The complete test suite must not wait seconds per retry.

Verify request counts with WireMock. For POST safety tests, assert exactly one request.

For the login token-clearing test, first perform a successful login on the same client, then return `401` for the second login and assert the original token is no longer retained.

### 13.2 BookingFlowTest

Add `src/test/java/domloge/courtbooker/BookingFlowTest.java`.

Use a mocked `BetterApiClient`, a small test strategy, an `AtomicLong` monotonic clock, and a fake sleeper that advances the clock by the requested duration without real waiting.

Add at least these tests:

```text
execute_availabilityChangesFrom422ToBookable_retriesAndBooks
execute_emptyAvailabilityThenBookable_retriesAndBooks
execute_nonRetryableAvailabilityError_propagatesImmediately
execute_retryDeadlineExpires_throwsBookingUnavailableException
execute_firstCourtConflictCartStillEmpty_reconcilesThenTriesNextCourt
execute_firstCourtConflictCartNonEmpty_abortsWithoutAnotherPost
execute_firstCourtConflictCartCannotBeRead_abortsWithoutAnotherPost
execute_firstCourtConflictReconciliationFieldsMissing_abortsWithoutAnotherPost
execute_allCourtsAtPreferredTimeLost_triesNextPreferredTime
execute_allCandidatesLost_refreshesAvailabilityUntilDeadline
execute_sameLostOccurrenceAppearsAgain_doesNotRetryItsPost
execute_genericCartHttp409_doesNotTryAnotherCourt
execute_cartAddTransportFailure_doesNotTryAnotherCourt
execute_cartAddSucceeds_checksOutExactlyOnce
execute_checkoutFails_doesNotTryAnotherCourt
execute_dryRun_selectsTopCandidateWithoutCartCalls
execute_courtNamesIncludeCourt1AndCourt10_ordersCourt1BeforeUnknownCourt10
execute_firstDuplicateFullSecondDuplicateBookable_usesBookableDuplicate
execute_liveRunCartNotEmpty_abortsBeforeAvailability
execute_liveRunPreflightCartFieldsMissing_abortsBeforeAvailability
execute_liveCourtIdentityMissing_abortsBeforeCartPost
execute_multipleCandidatesFirstAddSucceeds_stopsAfterOneCartPost
execute_elapsedClockWraps_expiryStillWorks
```

For the fallback test, verify that cart GET occurs between the conflict and second cart-add and that the fake sleeper is not called in between.

For result assertions, verify exactly one result after success.

For checkout assertions, verify `checkout(...)` once with the selected `CourtSlot` and only after one cart-add succeeds.

Add focused court-filter coverage proving that null status, non-`BOOK` status, zero spaces, blank ID, and null location are excluded, and that the complete ordering is Court 2, 3, 4, 5, 1, then stable unknown response order.

Add timing assertions proving sleep is capped by remaining time and a new HTTP request is not started after expiry.

### 13.3 Strategy Tests

Add:

- `TuesdayEveningBookingStrategyTest.java`
- `MondayEveningBookingStrategyTest.java`
- `SaturdayMorningBookingStrategyTest.java`

Required strategy cases:

```text
selectCandidateSlots_multipleTuesdayTimesBookable_returnsAllInPriorityOrder
selectCandidateSlots_preferredSlotNotBookable_excludesIt
selectCandidateSlots_noDesiredSlotsBookable_returnsEmptyList
```

The Monday and Saturday tests only need to prove their configured time is returned when bookable and excluded when full.

### 13.4 RunLogTest

Add `src/test/java/domloge/courtbooker/RunLogTest.java`.

Required case:

```text
complete_runAlreadyFailed_preservesFailedStatus
fail_sameReasonCalledTwice_recordsReasonOnce
append_writerAndReaderConcurrent_doesNotCorruptLog
```

### 13.5 BookingControllerTest

Add `src/test/java/domloge/courtbooker/BookingControllerTest.java`.

Required cases:

```text
executeRunSync_bookingFlowThrows_marksRunFailed
executeRunSync_bookingFlowSucceeds_marksRunCompleted
executeRunSync_concurrentRunActive_rejectsSecondRun
executeRun_secondManualRunSubmittedWhileFirstActive_rejectsBeforeExecutorQueue
executeRunSync_success_logsInBeforeBookingFlow
executeRunSync_failure_releasesPermitForNextRun
executeRun_executorRejectsSubmission_releasesPermitBeforeNotification
executeRunSync_successfulResultLog_doesNotContainCartResponseOrItemHash
```

Use mocks. Do not make real HTTP calls or send real webhooks.

### 13.6 ScheduleControllerTest and ScheduleServiceTest

Add `src/test/java/domloge/courtbooker/ScheduleControllerTest.java` and focused schedule-service coverage in `ScheduleServiceTest.java`.

Required cases:

```text
nextRun_jvmDefaultZoneIsNotLondon_returnsLondonTimeWithZone
observedCronTrigger_scheduleFires_recordsExpectedAndActualInstants
runSchedule_expectedExecutionMissing_doesNotFailBooking
```

Restore the JVM default timezone in a `finally` block in any test that changes it.

### 13.7 Configuration safety test

Add a small Spring configuration test or extend the application context test to assert the source-controlled default for `booking.confirm` is false and the timing defaults bind as `500ms` and `2m`.

## 14. Operational Documentation

Update `README.md` with a concise production runbook containing:

- Booking release is expected around 22:00 Europe/London for the checked Tuesday schedule.
- The schedule intentionally fires at `21:59:00` to login, verify an empty cart, and warm connections.
- Opening poll interval and retry window properties.
- `booking.confirm=false` is dry-run and `true` is live.
- The production schedule is loaded from `/app/data/schedules.json` on the PVC, not from the repository root file.
- Only one pod and one active booking run are allowed per account.
- Do not deploy during the booking window.
- Node clock synchronization is mandatory.
- How to inspect logs for request duration, server offset, polling attempts, cart conflicts, and first successful cart-add.

Include these node checks as examples:

```bash
timedatectl status
timedatectl timesync-status
chronyc tracking
```

Explain that a container shares its Kubernetes node's kernel clock. Setting a container timezone does not correct clock drift.

## 15. Credential Cleanup Required Before Deployment

The tracked Kubernetes manifest currently contains credential and webhook values. Never reproduce them in logs, tests, this plan, commit messages, or review output.

The implementation agent must perform repository cleanup but cannot perform real credential rotation without operator access:

1. Remove the concrete `Secret` resource and its values from tracked `k8s/deployment.yaml`.
2. Keep the Deployment's existing `secretKeyRef` entries; they should refer to a separately provisioned `court-booker-credentials` secret.
3. Modify the existing `k8s/README.md` instructions to create that secret out of band with placeholder values before applying the Deployment.
4. Do not create a local plaintext secret file in the repository.
5. Tell the user that the Better password and webhook must be rotated because removing current-file values does not erase Git history.

Also remove the existing `k8s/README.md` advice to edit secrets into the tracked manifest and the advice to scale to multiple replicas. Replace the scaling section with a warning that this application must remain at one replica because account authentication and cart state are shared external resources.

Do not attempt history rewriting as part of this task.

## 16. Verification Order

Run verification in this order and fix failures before continuing:

```bash
mvn -Dtest=BetterApiClientTest test
mvn -Dtest=BookingFlowTest test
mvn -Dtest=TuesdayEveningBookingStrategyTest,MondayEveningBookingStrategyTest,SaturdayMorningBookingStrategyTest test
mvn -Dtest=RunLogTest,BookingControllerTest test
mvn -Dtest=ScheduleControllerTest,ScheduleServiceTest test
mvn test
mvn clean package
```

Then inspect:

```bash
git diff --check
git status --short
git diff --stat
```

Read the final diff fully. Confirm no secret values, credentials, tokens, webhook URLs, generated build artifacts, or unrelated changes were added.

Do not claim success if any required test or build command fails. Report the exact failing command and failure reason.

## 17. Dry-Run Deployment Validation

Keep `booking.confirm=false` for the first deployment.

Validate all of these observations from one scheduled dry run:

- Only one pod exists.
- The PVC contains the intended enabled schedule.
- The schedule fires at `21:59:00` Europe/London.
- Login completes before the expected opening boundary.
- Dry-run does not call the cart endpoint. Confirmed-run empty-cart preflight ordering is verified by the mocked live-flow unit test, not by this dry-run observation.
- Availability `422` responses are logged as expected waiting, not fatal failures.
- Polling transitions to a bookable candidate without a three-second delay.
- The selected candidate time follows strategy priority.
- Court ordering follows Court 2, 3, 4, 5, 1, then unknown courts.
- Dry-run performs no cart or checkout requests.
- Logs contain HTTP duration and estimated server offset but no secrets or response tokens.
- Run history reports `COMPLETED` only for a genuinely successful dry-run flow and `FAILED` for opening timeout or other errors.

Before enabling live booking, the operator must:

- Verify node NTP/chrony synchronization.
- Rotate the exposed credentials and webhook.
- Verify the production PVC schedule rather than assuming root `schedules.json` is deployed.
- Set `booking.confirm=true` only in the live external ConfigMap or deployment configuration.
- Restart once outside the booking window and verify the effective configuration in startup logs without printing secrets.

## 18. Acceptance Criteria

The change is complete only when every criterion is true.

- A pre-opening availability `422` no longer terminates the run.
- After a normal pre-open response, a desired slot becoming bookable is detected within one configured 500 ms poll interval, excluding network latency and an already in-flight request. Rate limiting and safe-request retries are explicitly logged exceptions to this bound.
- Login occurs before availability polling in a scheduled run.
- Availability and slots safe requests have bounded timeouts and limited retries.
- Cart-add and checkout are never automatically resent after transport failure.
- Only the constrained Better application-level unavailable shape becomes `CourtUnavailableException`; generic cart HTTP errors never permit fallback.
- After `CourtUnavailableException`, a fresh cart GET must prove that the first POST had no effect before another court is attempted.
- A reconciled empty cart leads to the next court without a polling sleep.
- Exhausting a preferred time tries the next currently acceptable time.
- Validated application-level unavailable responses across all candidates trigger fresh availability lookup until the original overall timeout expires.
- One run creates no more than one successful `BookingResult`.
- A confirmed run aborts unless its preflight cart has an explicit zero count and an explicit empty items list; missing cart fields are never assumed empty.
- Checkout aborts unless the post-add cart contains exactly one item matching the selected court.
- A live cart-add is not sent unless the selected court exposes location ID, date, start time, and end time needed for post-add identity verification.
- Checkout is invoked once after success and never before success.
- Checkout failure does not trigger another cart-add.
- Failed booking flows remain `FAILED`; `complete()` cannot overwrite them.
- Manual and scheduled runs cannot execute concurrently within one process.
- A second manual request is rejected before it can wait in the executor queue.
- Kubernetes rollouts cannot create two application pods at once.
- Booking dates and cron previews consistently use `Europe/London`.
- Request logs expose duration, status, and approximate server clock offset without exposing sensitive bodies.
- Run/UI/webhook output contains no cart response serialization or cart item hash.
- Dry-run remains the repository default.
- All required tests and `mvn clean package` pass.
- The tracked manifest contains no concrete credentials or webhook secrets.

## 19. Final Report Expected From the Implementing Agent

When finished, report:

- Files changed and the purpose of each change.
- The final booking state-machine behavior in five to ten concise lines.
- Every verification command run and whether it passed.
- Any behavior that could not be tested against Better without a live booking.
- Confirmation that `booking.confirm` remains false in source control.
- Confirmation that no cart-add or checkout POST is transport-retried.
- Confirmation that concrete secrets were removed from the tracked manifest.
- A reminder that the operator must rotate the exposed credentials and webhook before deployment.

Do not commit, push, deploy, enable live booking, or rotate production credentials unless the user separately instructs you to do so.
