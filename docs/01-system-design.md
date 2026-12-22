# 01 – System Design

Status: **final for submission**. Section 0 says what is implemented and what is future work; every other section describes the implemented system unless it says otherwise.

<!-- toc -->
## Contents

- [0. What is implemented](#0-what-is-implemented)
- [1. Architecture diagram](#1-architecture-diagram)
- [2. Components and responsibilities](#2-components-and-responsibilities)
- [2b. Package structure](#2b-package-structure)
- [3. Data flow](#3-data-flow)
- [4. Concurrency strategy – defence in depth](#4-concurrency-strategy--defence-in-depth)
- [5. Transaction management rules (@Transactional)](#5-transaction-management-rules-transactional)
- [5b. Error handling – GlobalExceptionHandler](#5b-error-handling--globalexceptionhandler)
- [6. Future work: an availability cache (considered, not implemented)](#6-future-work-an-availability-cache-considered-not-implemented)
- [7. Failure modes](#7-failure-modes)
- [8. Observability](#8-observability)
- [9. Scalability and future evolution](#9-scalability-and-future-evolution)
- [10. Differentiators: what was planned and what was done](#10-differentiators-what-was-planned-and-what-was-done)
- [10b. Deployment shape](#10b-deployment-shape)
- [11. How GenAI was used in the design phase](#11-how-genai-was-used-in-the-design-phase)
<!-- /toc -->

## 0. What is implemented

| Area | Status |
|---|---|
| `GET /availability`, `POST /appointments` (with idempotency), `GET /appointments/{id}` | **implemented** and tested |
| No double booking under concurrency (exclusion constraints, advisory lock, retry loop) | **implemented**, proven by `BookingConcurrencyIT` |
| OpenAPI contract and Swagger UI, with a test that keeps the committed copy true | **implemented** |
| Correlation ids, business and platform metrics, health probes | **implemented** |
| CI with unit tests, build, component tests and a published image | **implemented** |
| `POST /appointments/{id}/cancel`, list and catalogue endpoints | designed in `04-api-design.md`, **not implemented** |
| Availability cache (Redis) | considered and **dropped** (section 6) |
| Distributed tracing, JSON logs, dashboards, transactional outbox, authentication, rate limiting | **future work** |

## 1. Architecture diagram

```mermaid
flowchart LR
    Client["Client / test harness<br/>(Swagger UI, cURL, IntelliJ HTTP client)"] -->|HTTP JSON| API

    subgraph Service["Scheduler service (Spring Boot, stateless, N instances)"]
        API["Controller layer<br/>request DTO validation,<br/>HTTP status, ApiResponse envelope"]
        SVC["Service layer<br/>business rules, transaction boundaries,<br/>assignment policy, idempotency"]
        REPO["Repository layer<br/>Spring Data JPA (entities)"]
        API --> SVC
        SVC --> REPO
    end

    REPO -->|JDBC / HikariCP| PG[("PostgreSQL<br/>source of truth<br/>exclusion constraints, advisory lock")]

    Service -.->|metrics, correlation-id logs, health| OBS["Prometheus scrape<br/>/actuator/prometheus"]
```

## 2. Components and responsibilities

| Component | Responsibility | Must **not** do |
|---|---|---|
| Controller | Bind and validate the request DTO, call the service, wrap the result in `ApiResponse<T>`, read `Idempotency-Key` | Contain business rules or touch repositories |
| Service | Business rules (working hours, qualification, assignment), transaction boundaries, retry orchestration, idempotency | Know about HTTP or JSON |
| Repository | Persistence and queries | Contain business decisions |
| PostgreSQL | **Source of truth** and final arbiter of "no double booking" | – |
| Metrics and logs | Show what the service is doing, and how often concurrent requests collide | Affect behaviour |

## 2b. Package structure

Layer-first, so a request can be traced by walking one folder per layer:

```
com.keyloop.scheduler
 |- controller/        HTTP adapters (AvailabilityController)       -> call services, return ApiResponse<T>
 |- dto/request/       request DTOs, bound and validated            (AvailabilityRequest)
 |- dto/response/      response DTOs and the envelope               (ApiResponse, ApiError, AvailabilityResponse, ...)
 |- service/           business rules and transactions              (AvailabilityService, SlotCalculator, ...)
 |- repository/        Spring Data JPA repositories                 (DealershipRepository, AppointmentRepository, ...)
 |- entity/            JPA entities mapped to the tables            (DealershipEntity, AppointmentEntity, ...)
 |- mapper/            entity -> model record conversion            (CatalogMapper)
 |- model/             immutable domain / read-model records        (Dealership, Slot, AppointmentWindow, ...)
 |- exception/         ErrorCode, domain exceptions, GlobalExceptionHandler
 |- config/            typed configuration and beans                (BookingProperties, ClockConfig)
 `- common/web/        cross-cutting web infrastructure             (CorrelationIdFilter)
```

Dependency direction: `controller -> service -> repository`. **Entities never leave the service layer**: repositories return entities (or projection records), services map them to `model` records, and controllers and DTOs only ever see records. Records are used for models and responses; entities are used for persistence. Controllers never touch repositories, services never touch HTTP types. Because the layers are separate packages, repositories and services must be `public`; the rule is therefore enforced by architecture tests (ArchUnit) rather than by package-private visibility.

## 3. Data flow

### 3.1 Check availability (read path)

1. `GET /availability` is bound to a request DTO and validated (all invalid fields are reported together).
2. The service loads the dealership with its weekly schedule, the service type, the candidate bays and qualified technicians, and the confirmed appointments of that day (7 SQL statements at most, asserted by a test).
3. The pure `SlotCalculator` decides which aligned start times fit the working hours, the bay buffer, the existing bookings and, optionally, the vehicle's own bookings.
4. The answer is *advisory*: someone may book between this answer and the customer's click, so booking re-validates against the database.

### 3.2 Book an appointment (write path)

```mermaid
sequenceDiagram
    participant C as Client
    participant Ctl as AppointmentController
    participant Svc as BookingService (no transaction)
    participant Idem as IdempotencyService
    participant Plan as BookingPlanner
    participant Tx as BookingTransaction
    participant DB as PostgreSQL

    C->>Ctl: POST /appointments (Idempotency-Key, JSON)
    Ctl->>Svc: book(key, command)
    Svc->>DB: customer exists, vehicle belongs to them? (404 / 403)
    Svc->>Idem: begin(customer, key, request hash)
    Idem->>DB: INSERT ... ON CONFLICT DO NOTHING (claim the key)
    alt the same request already finished
        Svc-->>C: replay the stored outcome (201, or the stored 409)
    else first time
        Svc->>Plan: plan(command)
        Plan->>DB: read: validate time rules, find free bays and technicians
        loop until a pair is accepted (bounded)
            Svc->>Tx: reserve(bay, technician)
            Tx->>DB: advisory lock (dealership, local day)
            Tx->>DB: INSERT appointment + mark the key complete (one transaction)
            alt an exclusion constraint refuses
                DB-->>Tx: conflict: transaction rolled back
                Tx-->>Svc: exception: drop that resource, try the next
            else accepted
                Tx-->>Svc: committed
            end
        end
        Svc-->>C: 201 Created, or 409 Conflict (stored for retries)
    end
```

Why the retry loop is **outside** the transaction is explained in section 5.

## 4. Concurrency strategy – defence in depth

The hard problem: two requests both see the last free slot and both try to take it.

| Layer | Mechanism | Role |
|---|---|---|
| 1 (correctness) | PostgreSQL **exclusion constraints** on `(bay_id, time_range)`, `(technician_id, time_range)` and `(vehicle_id, time_range)` for `status = 'CONFIRMED'` | The database *physically refuses* an overlapping row, whatever the application does or however many instances run. |
| 1b (no pile-up) | A PostgreSQL **advisory lock per dealership and day**, taken at the start of every booking transaction | Concurrent bookings of the same day queue instead of deadlocking on the constraints. Found by measurement, see below. |
| 2 (behaviour) | Service picks a free candidate pair, inserts, and on a constraint violation tries the next candidate (bounded) | Turns a conflict into a graceful outcome (another pair, or `409`). |
| 3 (safe retries) | `Idempotency-Key` with a stored request hash and outcome | A client retry after a timeout never creates a second appointment. |
| 4 (fast rejection) | Availability pre-check | Avoids useless inserts; **never** relied upon for correctness. |

### What a lost race looks like (verified by test)

`DatabaseInvariantsIT` fires 12 concurrent inserts at the same bay and time. In every run **exactly one succeeds**, which proves the invariant. The 11 losers do not all fail the same way:

- `23P01` `exclusion_violation`: the expected refusal, or
- `40P01` `deadlock_detected`: with several exclusion constraints (bay, technician, vehicle), two concurrent inserts can each wait for the other's uncommitted row; PostgreSQL aborts one as the deadlock victim. The row was **not** written.

Both mean "someone else got there first". The booking service therefore treats both the same way: roll back, take the next candidate pair in a **new** transaction, and answer `409 SLOT_UNAVAILABLE` when candidates run out. (In Spring, `40P01` surfaces as a `PessimisticLockingFailureException` subtype, not a `DataIntegrityViolationException`, so the classifier looks for the database error inside any wrapper; `BookingConflictsTest` asserts both.) A deadlock victim is also safe to retry because nothing was committed.

### Measured: why the advisory lock exists

The exclusion constraints alone are **correct but slow under contention**. With 12 requests racing for the last free slot, every run produced exactly one booking, but a race took about **38 seconds**: of 199 lost attempts, **177 were deadlock victims** (only 22 were clean `23P01` refusals). Concurrent inserts into three exclusion constraints wait on each other's uncommitted rows and deadlock, and PostgreSQL resolves each deadlock only after `deadlock_timeout` (1 second by default), so each request retried and waited again.

`BookingTransaction.reserve` therefore starts with `pg_advisory_xact_lock(dealershipId * 100000 + localDayNumber)`. Bookings for the same dealership and day queue on that lock (held only for the few milliseconds of the transaction, released automatically at commit) instead of colliding in the database. After the change the same races produced **no deadlocks at all**: every lost attempt is a clean bay, technician or vehicle conflict, and the whole 22-test concurrency suite runs in 17 seconds. `BookingConcurrencyIT` asserts each race finishes within 10 seconds, so a regression shows up as a failing test.

The constraints stay as the final guard (the lock is an optimisation of behaviour, not of correctness), and the deadlock retry stays as a safety net. The cost is that bookings for one dealership and day are serialised; each holds the lock for a very short transaction, and other dealerships and other days are unaffected (decision D18).

### Why not only optimistic locking (`@Version`)?

`@Version` detects a conflicting update to **one existing row**. Booking *inserts a new row*, so two concurrent bookings of the same slot touch **different rows** and never collide on a version. To use `@Version` we would have to invent a shared row (for example one row per bay per day) and update it on every booking, which serialises all bookings for that bay-day and complicates the model. The exclusion constraint expresses the real invariant ("no two confirmed intervals overlap for the same resource") directly. `@Version` is still used where it fits: updating an appointment's status (cancel) so concurrent cancel/modify does not silently overwrite.

### Why not only a higher isolation level?

`SERIALIZABLE` in PostgreSQL (SSI) would prevent the anomaly, but it requires retrying on serialization failures (`40001`) for *all* transactions, adds overhead, and the failure surface is broader than the one invariant we care about. It remains a valid alternative; the trade-off is in `02-technology-decisions.md`.

## 5. Transaction management rules (`@Transactional`)

1. The proxy only applies when the call goes **through the Spring proxy**. A method calling another `@Transactional` method **in the same class** (self-invocation) bypasses the proxy, so no transaction is started or rolled back as expected. I therefore split responsibilities into two beans: `BookingService` (orchestration, **no** transaction) and `BookingTransaction` (one `@Transactional` unit per attempt).
2. By default Spring rolls back on **unchecked** exceptions and `Error`. Checked exceptions do **not** roll back unless `rollbackFor` is set. Business failures are modelled as unchecked exceptions.
3. `@Transactional` works on **public** methods called from another bean, and only for beans created by Spring.
4. In PostgreSQL, after an error the current transaction is **aborted**; further statements fail. So a retry cannot happen *inside* the same transaction. It must happen outside, which is exactly what the orchestrator/transaction split achieves.
5. Use `saveAndFlush` (or an explicit flush) so a constraint violation surfaces inside the method rather than at commit time.
6. Keep transactions short: **no remote calls, no sleeping** inside them.
7. Read-only queries use `@Transactional(readOnly = true)`.

## 5b. Error handling – `GlobalExceptionHandler`

**Rule:** the service layer throws **unchecked** domain exceptions; controllers never catch; one `@RestControllerAdvice` (`GlobalExceptionHandler`, extending `ResponseEntityExceptionHandler`) turns everything into an `ApiResponse` error envelope (never a raw exception or stack trace). Because the exceptions are unchecked, `@Transactional` rolls back on them by default.

### Exception hierarchy

```
SchedulerException (abstract, RuntimeException) -> carries an ErrorCode (code, HTTP status, title)
 |- ResourceNotFoundException            404  dealership / vehicle / service type / appointment not found
 |- VehicleNotOwnedException             403  the vehicle does not belong to the requesting customer
 |- InvalidBookingRequestException       422  past time, outside working hours, not on a 15-minute boundary, beyond booking window
 |- ServiceNotAvailableAtDealershipException 422  no bay type or no qualified technician exists at that dealership at all
 |- SlotUnavailableException             409  no free bay + technician pair (also after retries lost a race)
 |- VehicleAlreadyBookedException        409  vehicle has an overlapping confirmed appointment
 |- IdempotencyKeyReusedException        422  same key, different request body
 |- RequestInProgressException           409  same key is still being processed
 |- AppointmentStateException            409  e.g. cancelling an appointment that has already started
```

### Mapping table

| Cause | HTTP | `code` |
|---|---|---|
| Bean-validation failure on a body (`MethodArgumentNotValidException`) | 400 | `VALIDATION_FAILED` (with a field error list) |
| Invalid query parameter / path variable (`ConstraintViolationException`, type mismatch) | 400 | `INVALID_PARAMETER` |
| Malformed JSON, missing `Idempotency-Key` header | 400 | `MALFORMED_REQUEST` / `MISSING_HEADER` |
| `VehicleNotOwnedException` | 403 | `VEHICLE_NOT_OWNED` |
| `ResourceNotFoundException` | 404 | `RESOURCE_NOT_FOUND` |
| `SlotUnavailableException`, `VehicleAlreadyBookedException`, `RequestInProgressException`, `AppointmentStateException` | 409 | specific code each (`APPOINTMENT_STATE_INVALID` for the last) |
| `OptimisticLockingFailureException` (concurrent cancel) | 409 | `CONCURRENT_MODIFICATION` |
| `InvalidBookingRequestException`, `IdempotencyKeyReusedException`, `ServiceNotAvailableAtDealershipException` | 422 | specific code each |
| Database or connection pool unavailable (`CannotCreateTransactionException`, pool timeout) | 503 + `Retry-After` | `SERVICE_UNAVAILABLE` |
| Any other `Exception` | 500 | `INTERNAL_ERROR` (generic message) |

### Response envelope (`ApiResponse<T>`)

Every endpoint answers with the same envelope; `T` is the endpoint's response DTO. Unused members are omitted.

```json
{
  "success": true,
  "data": { "dealershipId": 1, "slots": [ ... ] },
  "meta": { "correlationId": "7f3c...", "timestamp": "2026-03-01T10:15:30Z" }
}
```

```json
{
  "success": false,
  "error": {
    "code": "SLOT_UNAVAILABLE",
    "title": "Slot no longer available",
    "detail": "No bay and qualified technician are free for 2026-03-02T09:00+07:00 (90 min).",
    "path": "/api/v1/appointments",
    "errors": [ { "field": "date", "message": "has an invalid format" } ]
  },
  "meta": { "correlationId": "7f3c...", "timestamp": "2026-03-01T10:15:30Z" }
}
```

`errors` appears only for input validation problems and lists **all** invalid fields at once. Clients switch on `error.code`, never on `detail`. The HTTP status line still carries the status; the envelope does not replace it.

### Rules

1. **Translate low-level errors where the knowledge is.** The booking service catches `DataIntegrityViolationException`, reads the **constraint name** (see `03-database-design.md`, section 4) and throws the matching domain exception. The handler's own `DataIntegrityViolationException` branch is only a safety net.
2. **Never leak internals.** No SQL, constraint names, class names or stack traces in a response. Messages describe the business problem.
3. **Log by severity.** 4xx: `INFO`/`WARN` without a stack trace (client mistakes are not alerts). 5xx: `ERROR` with the stack trace and the correlation id, and increment an error metric.
4. **Every response carries `meta.correlationId`** (also the `X-Correlation-Id` header), matching the log lines.
5. **One test per mapping** (`@WebMvcTest`): each exception yields the documented status, `code` and body.

## 6. Future work: an availability cache (considered, not implemented)

The first plan used Redis to speed up `GET /availability`. It was **dropped** because it is not needed: the endpoint needs at most 7 SQL statements, and that number does not grow with the amount of data (`AvailabilityQueryBudgetIT`). A cache would also add a case this service does not otherwise have, a slot shown as free that was just taken, and infrastructure and invalidation to get right.

If measurements ever show that the database is the bottleneck for reads, the design is: Redis shared across instances, key `availability:{dealershipId}:{serviceTypeId}:{date}`, a 30 s TTL, keys deleted after a booking or cancellation, and a fall-back to PostgreSQL when Redis is down. The cache would be strictly advisory, because only PostgreSQL may decide a booking.

## 7. Failure modes

| Failure | Behaviour |
|---|---|
| Two clients book the last slot | One `201`, the other `409 SLOT_UNAVAILABLE` (verified by `BookingConcurrencyIT`). |
| Many clients race for one slot | Exactly one booking; the others get `409`; no deadlock storm (each race must finish within 10 s in the test). |
| Client times out and retries | The same `Idempotency-Key` returns the original appointment (or the stored `409`). |
| The same key arrives twice at once | One request does the work; the other gets `409 REQUEST_IN_PROGRESS` and can retry. |
| App crashes mid-booking | The transaction rolls back, so nothing is half-written; the unfinished key claim is taken over after 30 s. |
| A request runs so long that its key claim was taken over | Its own `complete` fails, its transaction rolls back, and it cannot create a second appointment. |
| Deadlock victim inside PostgreSQL | Nothing was written; the attempt is retried (bounded). With the advisory lock this should not happen. |
| Database or connection pool unavailable | `503` with `Retry-After`; the readiness probe fails. |

## 8. Observability

- **Logs:** one line per event, each carrying the request's correlation id (taken from a safe `X-Correlation-Id` or generated); 4xx are logged as one line, 5xx with the stack trace. The correlation id is also in the response header and in `meta.correlationId`, so a client report can be matched to the server log.
- **Business metrics (Micrometer, Prometheus):**
  - `scheduler_bookings_total{outcome}`: created, replayed, slot_unavailable, vehicle_already_booked, invalid_booking_request, and so on;
  - `scheduler_booking_duration_seconds{outcome}`;
  - `scheduler_booking_conflicts_total{kind}`: bay, technician, vehicle, transient. This shows how often concurrent requests collide, which is the first thing to look at under load, and it is how the deadlock problem of section 4 would show up in production.
- **Platform metrics from Spring Boot:** HTTP latency and counts, the connection pool (`hikaricp_*`), JVM and GC.
- **Health:** `/actuator/health/liveness` and `/actuator/health/readiness` (the database is part of readiness).
- **Not implemented:** distributed tracing (OpenTelemetry), JSON log format, dashboards and alerts. With a single deployable service, traces would add little yet.
- **Security note:** the metrics and health endpoints are open in this demo. In production they belong on a separate management port behind authentication.

## 9. Scalability and future evolution

- Stateless service tier scales horizontally; correctness lives in the database.
- Reads can move to replicas; availability can be partitioned by dealership; a cache (section 6) is available as a later step.
- Hot dealership contention is bounded because constraints are per resource.
- Notifications: publish `AppointmentConfirmed` through a **transactional outbox** to a broker *(documented extension, not baseline)*.

## 10. Differentiators: what was planned and what was done

| # | Idea | Status |
|---|---|---|
| 1 | Invariants enforced by the database, proven by a concurrency test that asserts the database state | **done** (`DatabaseInvariantsIT`, `BookingConcurrencyIT`) |
| 2 | Durable `Idempotency-Key` in PostgreSQL | **done** |
| 3 | Redis availability cache with a k6 benchmark | **not done**: Redis was dropped (section 6) |
| 4 | Architecture tests (ArchUnit) | **not done**: the layer rules are kept by package structure and review |
| 5 | Mutation testing with PIT | **not done as a tool**; 9 deliberate mutations were applied by hand and all were caught |
| 6 | Prometheus and Grafana in Docker Compose | **partly**: metrics are exposed for Prometheus; no Grafana |
| 7 | CI with GitHub Actions | **done**: unit tests, build, component tests, image |

Added along the way: a per-day advisory lock found by measuring (D18), a test that fixes the number of SQL statements per request (no N+1), a guard against time-zone bugs (tests run in `Pacific/Auckland`), and an OpenAPI contract test that keeps `docs/openapi.yaml` true.

## 10b. Deployment shape

A **modular monolith**: one deployable service and one database. See decision D14 in `02-technology-decisions.md`.

## 11. How GenAI was used in the design phase

I used Claude Code (Anthropic's AI coding agent) throughout. In the design phase I used it more as a critic and a drafter than as an author: I set the goals and constraints and it proposed, challenged and wrote things down, and I decided. The README has the full AI collaboration narrative; this is the design-phase part.

**How it went**
1. **Constraints first, from me.** Scenario A, backend only, Java and Spring, a controller-service-repository structure, PostgreSQL, and a modular monolith rather than microservices (decision D14).
2. **Requirements and assumptions.** I asked the AI to restate the brief, list the ambiguities and propose explicit assumptions. It produced 14 (A1 to A14, `00-requirements-and-scenario-choice.md`), which I reviewed and accepted.
3. **The AI pushed back on two of my ideas** rather than simply agreeing:
   - I proposed Redis (with a short TTL) for the real-time availability check. It explained that a cache can be stale, evicted or down, so only the database may decide a booking. Measurement later showed the endpoint needs 7 statements, and I dropped the cache entirely (section 6).
   - I proposed optimistic locking with `@Version` to stop double booking. It explained that booking inserts a new row, so two concurrent bookings never touch the same version; the design uses PostgreSQL exclusion constraints, and `@Version` is kept for status changes (section 4).
4. **Every decision recorded with its alternatives and costs** (`02-technology-decisions.md`), so I could defend each one, and I asked "why" until I could.
5. **Design reviewed in steps**: database, then API contract, then one endpoint at a time; I approved each step before the next began. My own changes at review time included: the error for someone else's vehicle became `403` instead of `422`, and I asked for a written justification of virtual threads versus a thread pool and for a central `GlobalExceptionHandler` to be added to the design.

**What I rejected or changed from its proposals:** "check availability, then insert" (a race condition); RFC 7807 problem details, replaced by one `ApiResponse` envelope I preferred; `JdbcClient` for reads, replaced by JPA entities (also my preference); microservices.

**Where the design was wrong and evidence corrected it**
- The first version relied on the exclusion constraints alone. A concurrency test showed correct results but about 38 s for a race of 12 requests, because concurrent inserts deadlock and PostgreSQL resolves each deadlock only after one second. The design gained an advisory lock per dealership and day (section 4, D18).
- The design first stored a copy of the response for idempotent replays; implementing it showed that a reference to the appointment is simpler (migration V3).
- A note claimed that two queries see "one consistent snapshot", which is false under PostgreSQL's default isolation; it was corrected.

**How the design was verified:** each claim became a test: the invariants and the race tests, idempotency against a real database, the number of SQL statements, time zones, and the API contract.

