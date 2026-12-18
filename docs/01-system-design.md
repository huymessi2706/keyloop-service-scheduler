# 01 – System Design

Status: **draft for review**. Items marked *(proposed)* are pending approval and are not yet part of the baseline.

<!-- toc -->
## Contents

- [1. Architecture diagram](#1-architecture-diagram)
- [2. Components and responsibilities](#2-components-and-responsibilities)
- [2b. Package structure](#2b-package-structure)
- [3. Data flow](#3-data-flow)
- [4. Concurrency strategy – defence in depth](#4-concurrency-strategy--defence-in-depth)
- [5. Transaction management rules (@Transactional)](#5-transaction-management-rules-transactional)
- [5b. Error handling – GlobalExceptionHandler](#5b-error-handling--globalexceptionhandler)
- [6. Caching design (Redis)](#6-caching-design-redis)
- [7. Failure modes](#7-failure-modes)
- [8. Observability](#8-observability)
- [9. Scalability and future evolution](#9-scalability-and-future-evolution)
- [10. Approved differentiators](#10-approved-differentiators)
- [10b. Deployment shape](#10b-deployment-shape)
- [11. How GenAI was used in the design phase](#11-how-genai-was-used-in-the-design-phase)
<!-- /toc -->

## 1. Architecture diagram

```mermaid
flowchart LR
    Client["Client / test harness<br/>(Swagger UI, cURL, k6)"] -->|HTTPS JSON| API

    subgraph Service["Scheduler service (Spring Boot, stateless, N instances)"]
        API["Controller layer<br/>validation, DTO mapping,<br/>HTTP status, `ApiResponse` envelope"]
        SVC["Service layer<br/>business rules, @Transactional,<br/>assignment policy, idempotency"]
        REPO["Repository layer<br/>Spring Data JPA + native queries"]
        CACHE["Availability cache adapter"]
        API --> SVC
        SVC --> REPO
        SVC --> CACHE
    end

    REPO -->|JDBC / HikariCP| PG[("PostgreSQL<br/>source of truth<br/>exclusion constraints")]
    CACHE -->|short TTL| REDIS[("Redis<br/>availability cache only")]

    Service -.->|metrics, traces, JSON logs| OBS["Observability<br/>Prometheus / OpenTelemetry"]
```

## 2. Components and responsibilities

| Component | Responsibility | Must **not** do |
|---|---|---|
| Controller | Bind and validate the request DTO, call the service, wrap the result in `ApiResponse<T>`, read `Idempotency-Key` | Contain business rules or touch repositories |
| Service | Business rules (working hours, qualification, assignment), transaction boundaries, retry orchestration, idempotency | Know about HTTP or JSON |
| Repository | Persistence and queries, including the native availability queries | Contain business decisions |
| Availability cache | Cache computed free windows; invalidate on booking/cancel | Be trusted for correctness |
| PostgreSQL | **Source of truth** and final arbiter of "no double booking" | – |
| Redis | Reduce read load for `GET /availability` | Decide whether a booking is allowed |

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

1. `GET /availability?dealershipId&serviceTypeId&date` reaches the controller.
2. Service looks for `availability:{dealership}:{serviceType}:{date}` in Redis.
3. **Hit** → return. **Miss** → compute free windows from PostgreSQL, store with a short TTL (e.g. 30 s), return.
4. The response is *advisory*: it can be slightly stale, so a booking always re-validates against the database.

### 3.2 Book an appointment (write path)

```mermaid
sequenceDiagram
    participant C as Client
    participant Ctl as Controller
    participant Orc as BookingService (orchestrator, no tx)
    participant Tx as BookingTransaction (@Transactional)
    participant DB as PostgreSQL
    participant R as Redis

    C->>Ctl: POST /appointments (Idempotency-Key)
    Ctl->>Orc: book(command)
    Orc->>DB: look up idempotency key
    alt key already completed
        Orc-->>C: 200/201 stored response (replay)
    else new key
        loop up to N candidate (bay, technician) pairs
            Orc->>Tx: tryReserve(command, candidate)
            Tx->>DB: INSERT appointment (CONFIRMED)
            alt exclusion constraint violated
                DB-->>Tx: 23P01 conflict
                Tx-->>Orc: rolled back (RuntimeException)
            else inserted
                Tx-->>Orc: committed
            end
        end
        Orc->>R: invalidate availability keys for that dealership + date
        Orc-->>C: 201 Created / 409 Conflict
    end
```

Why the retry loop is **outside** the transaction is explained in §5.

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
6. Keep transactions short: **no remote calls, no Redis calls, no sleeping** inside them.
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

## 6. Caching design (Redis)

- **Purpose:** absorb the read-heavy availability endpoint. It is an optimisation, not a source of truth.
- **Key:** `availability:{dealershipId}:{serviceTypeId}:{yyyy-MM-dd}`; **TTL:** 30 s (configurable).
- **Invalidation:** after a successful booking or cancellation, delete the keys for that dealership and date. The TTL bounds staleness if invalidation is missed.
- **Stampede protection:** a short per-key lock (or single flight) so one request recomputes while others wait.
- **Failure mode:** if Redis is down, the service falls back to PostgreSQL (and records a metric). The booking path does not depend on Redis at all.
- **Consequence:** a client may be shown a slot that was just taken. The booking then returns `409` with a clear message. This is an accepted, documented trade-off.

## 7. Failure modes

| Failure | Behaviour |
|---|---|
| Two clients book the last slot | One `201`, the other `409` (verified by a concurrency test). |
| Client times out and retries | Same `Idempotency-Key` returns the original result. |
| Redis unavailable | Availability degrades to database queries; booking unaffected. |
| App crashes mid-booking | Transaction rolls back; nothing is partially written. |
| Database unavailable | `503` with a stable error body; health check fails. |

## 8. Observability

- **Logs:** structured JSON, with a `correlationId` (from `X-Correlation-Id` or generated) in the MDC.
- **Metrics (Micrometer → Prometheus):** `booking.attempts`, `booking.conflicts`, `booking.success`, booking latency histogram, availability cache hit ratio, DB pool usage.
- **Traces:** OpenTelemetry spans around controller, service, repository and Redis calls.
- **Health:** `/actuator/health` (DB, Redis), liveness and readiness probes.

## 9. Scalability and future evolution

- Stateless service tier scales horizontally; correctness lives in the database.
- Reads can move to replicas; availability can be partitioned by dealership.
- Hot dealership contention is bounded because constraints are per resource.
- Notifications: publish `AppointmentConfirmed` through a **transactional outbox** to a broker *(documented extension, not baseline)*.

## 10. Approved differentiators

1. Database-enforced invariants for bay, technician **and vehicle**, proven by a concurrency test that fires N parallel bookings and then asserts, directly in the database, that no overlapping confirmed intervals exist.
2. `Idempotency-Key` stored durably in PostgreSQL.
3. Redis availability cache **with a k6 benchmark with and without it**; the cache stays only if the measured numbers justify it.
4. Architecture tests (ArchUnit) enforcing the 3-layer and module rules.
5. Mutation testing (PIT) on the core scheduling logic.
6. Prometheus and Grafana in Docker Compose.
7. CI with GitHub Actions (build, tests, coverage).

Documented as future work only (not implemented): transactional outbox with an `AppointmentConfirmed` event, and a tentative booking "hold".

## 10b. Deployment shape

A **modular monolith**: one deployable, modules `catalog`, `scheduling`, `customer`, each with controller/service/repository. See decision D14 in `02-technology-decisions.md`.

## 11. How GenAI was used in the design phase

*To be completed from the real working log at the end, not written in advance.* It will describe: the prompts used to challenge this design, what the AI proposed, what I rejected and why (for example the initial "check availability then insert" approach, which has a race condition), and how the final design was verified.
