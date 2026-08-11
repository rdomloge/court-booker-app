# Court Booker Application

A Spring Boot application for managing court bookings.

## Technologies

- Java 17
- Spring Boot 3.2.1
- Spring Web
- Spring Data JPA
- H2 Database (in-memory)
- Maven

## Getting Started

### Prerequisites

- Java 17 or higher
- Maven 3.6+

### Running the Application

```bash
mvn spring-boot:run
```

The application will start on `http://localhost:8080`

### H2 Console

Access the H2 database console at: `http://localhost:8080/h2-console`

- JDBC URL: `jdbc:h2:mem:courtdb`
- Username: `sa`
- Password: (leave empty)

## Building the Application

```bash
mvn clean package
```

## Running Tests

```bash
mvn test
```

## Production Runbook

### Booking window and schedule

- Better releases Tuesday badminton slots around **22:00 Europe/London**. The checked-in
  Tuesday schedule fires at **21:59:00** deliberately: the extra minute covers login, the
  empty-cart preflight check, HTTP connection warming, and transient API latency before
  the release boundary.
- Pre-opening availability requests return HTTP 422. The flow treats these as expected
  waiting and polls through the boundary; they are not failures.
- **The production schedule is loaded from `/app/data/schedules.json` on the PVC**, not
  from this repository's root `schedules.json`. Changing the root file does not change
  production — edit or recreate the persisted schedule through the application UI or API.

### Configuration

| Property | Default | Meaning |
|---|---|---|
| `booking.confirm` | `false` | `false` = dry-run (no cart or checkout calls); `true` = live booking. The live value must be an explicit deployment decision set in external configuration, never in source control. |
| `booking.opening.poll-interval` | `500ms` | Sleep between availability polls during the opening window. |
| `booking.opening.retry-window` | `2m` | Overall opening timeout, measured monotonically from just before the first availability request. |

### Operational rules

- **Write timeouts are impatient (2s) and retries are never blind.** At release time the
  API is at peak load and slots vanish in seconds. A cart-add that gets no answer within
  2s is reconciled against a fresh cart GET before anything else: if the court landed in
  the cart, the run proceeds straight to checkout; if the cart is provably empty, the same
  court is re-sent immediately; any other cart state aborts. Checkout follows the same
  discipline — an emptied cart after an unanswered checkout send means the order completed
  on the server. The reconciliation GET is itself polled through transient failures
  (timeouts, 429s, 5xxs) for the rest of the retry window — reads are idempotent, and
  giving up early with the cart state unknown is the only unsafe move. Only a closed
  window or a non-transient rejection aborts the run. The pre-checkout "exactly one
  matching item" verification backstops every recovery path.
- **One pod, one run.** Only one pod and one active booking run are allowed per account.
  The Deployment uses `strategy: Recreate` and an in-process permit enforces one run at a
  time. Never scale beyond one replica.
- **Do not deploy during the booking window.** A rollout restarts the only pod.
- **Node clock synchronization is mandatory.** A container shares its Kubernetes node's
  kernel clock; setting a container timezone does not correct clock drift. Verify on the
  node:

  ```bash
  timedatectl status
  timedatectl timesync-status
  chronyc tracking
  ```

### Reading the logs

Each HTTP attempt logs one structured line:

```text
http op=availability attempt=1 status=422 elapsedMs=87 serverOffsetMs=-140
```

- `op`/`attempt`/`status`/`elapsedMs` — request duration and outcome per attempt.
- `serverOffsetMs` — estimated Better server clock offset from the HTTP `Date` header
  (one-second precision; diagnostic only, useful for distinguishing local clock skew
  from scheduler delay or API latency).
- Schedule firings log `expectedUtc`, `actualUtc`, and `schedulerDelayMs` to expose
  scheduler delay.
- The run log shows `Waiting for opening: attempt N` lines for polling progress
  (first attempt, then every tenth), `taken by another customer` for cart conflicts,
  and `Cart-add confirmed for <court> at <time> after <n> ms` for the first successful
  cart-add.

No credentials, tokens, response bodies, or cart item hashes appear in logs, run
output, or webhook messages.
