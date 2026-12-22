# 02 – Technology Decisions and Trade-offs

<!-- toc -->
## Contents

- [D1 – Language and framework: Java 21 + Spring Boot 3](#d1--language-and-framework-java-21--spring-boot-3)
- [D2 – Architecture: classic 3 layers (controller → service → repository)](#d2--architecture-classic-3-layers-controller--service--repository)
- [D3 – Primary store: PostgreSQL](#d3--primary-store-postgresql)
- [D4 – How to prevent double booking](#d4--how-to-prevent-double-booking)
- [D5 – Cache: none in this version (Redis was considered)](#d5--cache-none-in-this-version-redis-was-considered)
- [D6 – Data access: ORM (Spring Data JPA / Hibernate) for persistence, records for models and responses](#d6--data-access-orm-spring-data-jpa--hibernate-for-persistence-records-for-models-and-responses)
- [D7 – Schema migrations: Flyway](#d7--schema-migrations-flyway)
- [D8 – API style: REST + OpenAPI (springdoc)](#d8--api-style-rest--openapi-springdoc)
- [D9 – Testing: JUnit 5, Mockito, Testcontainers (real PostgreSQL)](#d9--testing-junit-5-mockito-testcontainers-real-postgresql)
- [D10 – Concurrency model: virtual threads for request handling (Java 21)](#d10--concurrency-model-virtual-threads-for-request-handling-java-21)
- [D11 – Idempotency: a PostgreSQL table, claimed with one atomic statement](#d11--idempotency-a-postgresql-table-claimed-with-one-atomic-statement)
- [D12 – Observability: correlation-id logs and Micrometer metrics (Prometheus)](#d12--observability-correlation-id-logs-and-micrometer-metrics-prometheus)
- [D13 – Packaging and runtime: Docker Compose for the database, a container image for the service](#d13--packaging-and-runtime-docker-compose-for-the-database-a-container-image-for-the-service)
- [D14 – Deployment shape: modular monolith (not microservices)](#d14--deployment-shape-modular-monolith-not-microservices)
- [D15 – Error handling and response envelope: ApiResponse<T> + one @RestControllerAdvice](#d15--error-handling-and-response-envelope-apiresponset--one-restcontrolleradvice)
- [D17 – Lombok for constructors and entity accessors](#d17--lombok-for-constructors-and-entity-accessors)
- [D18 – Serialising same-day bookings with a PostgreSQL advisory lock](#d18--serialising-same-day-bookings-with-a-postgresql-advisory-lock)
<!-- /toc -->

Each decision lists the chosen option, the alternatives I considered, why I chose it, what it costs me, and when I would revisit it.

Status: **final for submission**. Each decision says what was chosen, what was rejected and what it costs; where a decision changed during the work, the entry says so.

## D1 – Language and framework: Java 21 + Spring Boot 3

- **Alternatives:** Kotlin/Spring, Node.js (NestJS), Go, .NET.
- **Why:** mature transaction management (`@Transactional`), first-class JPA/JDBC and PostgreSQL support, strong testing ecosystem (JUnit 5, Mockito, Testcontainers), and it is the stack I can defend most deeply. Java 21 brings virtual threads and records.
- **Trade-offs:** more boilerplate and a slower startup than Go/Node; larger memory footprint.
- **Revisit when:** startup time or memory cost dominates (serverless/scale-to-zero), where native image or another runtime may fit better.

## D2 – Architecture: classic 3 layers (controller → service → repository)

- **Alternatives:** hexagonal/ports-and-adapters, CQRS, a single "fat controller".
- **Why:** the requirement is clear separation of business logic from the web layer; three layers are easy to read, test and review, and map directly to Spring stereotypes. Packages are **layer-first** (`controller`, `service`, `repository`, `dto/request`, `dto/response`, `model`, `exception`), so tracing a request means walking one folder per layer. An architecture test (ArchUnit) can enforce the dependency direction *(proposed)*.
- **Trade-offs:** repositories can leak persistence details upward; the service layer can grow into an anemic "god service". Mitigated by small services and a separate `BookingTransaction` bean.
- **Revisit when:** multiple delivery mechanisms (REST, messaging) or complex domain rules justify hexagonal.

## D3 – Primary store: PostgreSQL

- **Alternatives:** MySQL, MongoDB, DynamoDB, an in-memory store.
- **Why:** the data is relational (vehicle, customer, dealership, service type, bay, technician). Most importantly, PostgreSQL supports **exclusion constraints on ranges** (`EXCLUDE USING gist`), which let the database enforce "no overlapping confirmed intervals per resource". MySQL has no equivalent, and document stores would push this guarantee into application code.
- **Trade-offs:** needs the `btree_gist` extension; range types and constraints are PostgreSQL-specific, which reduces portability; vertical scaling of the primary has limits.
- **Revisit when:** write volume outgrows one primary (then partition by dealership) or the company standardises on another engine.

## D4 – How to prevent double booking

| Option | Pros | Cons |
|---|---|---|
| **A. Exclusion constraints (chosen)** | Correct by construction, independent of app instances, no extra round trips, cheap | PostgreSQL-specific; conflicts surface as exceptions to handle |
| B. Optimistic locking (`@Version`) | Portable, standard JPA | Detects conflicts on **one existing row**; booking inserts new rows, so nothing collides. Needs an artificial shared row per resource per day, which serialises bookings |
| C. Pessimistic locking (`SELECT … FOR UPDATE` on bay/technician rows) | Simple mental model, portable | Locks reduce throughput, deadlock risk (mitigated by locking in id order), still needs an overlap query |
| D. `SERIALIZABLE` isolation + retry | Strongest generic guarantee | Retries needed everywhere, more overhead and false-positive failures |
| E. Application check, then insert | Easy | **Race condition**; not acceptable |

- **Decision:** A for correctness, plus a bounded retry over candidate pairs in the service and a per-day advisory lock that stops concurrent bookings deadlocking (D18). `@Version` is used for status changes (cancel). B/C/D are documented alternatives.
- **Trade-off accepted:** tied to PostgreSQL. I consider that acceptable because correctness of a hard invariant is worth more than portability here.

## D5 – Cache: none in this version (Redis was considered)

- **Decision:** there is no cache. `GET /availability` reads PostgreSQL directly.
- **Why:** measured, the endpoint needs at most 7 SQL statements and that number does not grow with the data (`AvailabilityQueryBudgetIT`). A cache would add a case this service does not otherwise have (a slot shown as free that was just taken), plus infrastructure and invalidation to get right, for a speed-up nobody has shown to be needed.
- **If it were needed:** Redis, shared across instances (an in-process cache would give each instance its own view); key `availability:{dealership}:{serviceType}:{date}`; a 30 s TTL; keys deleted after a booking or cancellation; a fall-back to PostgreSQL when Redis is down. It would be strictly advisory: only PostgreSQL may decide a booking, otherwise the race condition returns. Not implemented.
- **History:** the first plan used Redis. The dependency, configuration and test container existed for a while and were removed because nothing used them.
- **Revisit when:** load measurements show that reads are the bottleneck.

## D6 – Data access: ORM (Spring Data JPA / Hibernate) for persistence, records for models and responses

- **Decision:** persistence uses **JPA entities** (`entity/`) with **Spring Data repositories** (`repository/`). **Records** are used only for the immutable domain/read models (`model/`) and the response DTOs (`dto/response/`). A record cannot be an entity (Hibernate needs a non-final class with a no-arg constructor), so the two kinds of class are deliberately separate.
- **Rules that keep the layers honest:**
  - Entities never leave the service layer. Services load entities, map them to model records through `mapper/CatalogMapper`, and return the records.
  - Where a query only needs a few columns, the repository projects **straight into a record** with a JPQL constructor expression (`select new ...AppointmentWindow(...)`), so no entity is built for it.
  - Associations that the code never traverses stay as plain ids (for example `AppointmentEntity.serviceBayId`). The database already enforces integrity with composite foreign keys and exclusion constraints (docs/03), and plain ids avoid accidental lazy loading.
  - Where the aggregate really is a graph (a dealership and its weekly schedule, a technician and their qualifications) the entity maps it (`@ElementCollection`, `@ManyToMany`), loaded in one query with `join fetch`.
  - `ddl-auto: validate`: Flyway owns the schema (D7), and Hibernate refuses to start if an entity disagrees with it.
- **Why:** one consistent way to access data, standard and well-known tooling, dirty checking and `@Version` for the write side (cancel, booking), and the entity/record split keeps persistence concerns out of the business rules.
- **Alternatives:** `JdbcClient` or jOOQ for reads with JPA only for writes (my first plan), plain JDBC, MyBatis.
- **Trade-offs and what I did about them:**
  - *N+1 queries.* An ORM can quietly turn one request into hundreds of statements. `AvailabilityQueryBudgetIT` fixes a budget (at most 7 statements) and proves the count does not grow with the data.
  - *Mapping layer.* Entity to record mapping is extra code (`CatalogMapper`).
  - *Hibernate surprises.* Setting `hibernate.jdbc.time_zone` made Hibernate shift `TIME` columns by the JVM's UTC offset, turning opening hours `08:00-17:00` into `15:00-00:00` on a machine in UTC+7 but not on a UTC CI server. The setting was removed, and every test JVM now runs in `Pacific/Auckland` (neither UTC nor the developer's zone) so a bug of this kind fails everywhere (`CatalogServiceIT` guards it).
  - *Coverage.* Getters on entities that are not read yet count as uncovered lines.
- **Revisit when:** most queries become complex reporting SQL, where jOOQ would give type-safe SQL.

## D7 – Schema migrations: Flyway

- **Alternatives:** Liquibase, Hibernate `ddl-auto`.
- **Why:** plain, reviewable SQL migrations, including `CREATE EXTENSION btree_gist` and the exclusion constraints, which ORM auto-DDL cannot express. `ddl-auto` is set to `validate`.
- **Trade-offs:** hand-written SQL; rollbacks are manual.

## D8 – API style: REST + OpenAPI (springdoc)

- **Alternatives:** GraphQL, gRPC.
- **Why:** the brief asks for a RESTful API; the resources (appointments, availability) are naturally resources. OpenAPI doubles as the "client contract" the brief allows. Every response uses the `ApiResponse<T>` envelope (see D15).
- **Trade-offs:** over/under-fetching compared with GraphQL; no streaming.

## D9 – Testing: JUnit 5, Mockito, Testcontainers (real PostgreSQL)

- **Alternatives:** H2 in-memory.
- **Why:** H2 does **not** support exclusion constraints, so tests on it would pass while the real invariant is untested. Testcontainers runs the same PostgreSQL as production.
- **Trade-offs:** needs Docker, slower than H2. Mitigated by reusing one container across the test suite.

## D10 – Concurrency model: virtual threads for request handling (Java 21)

**First, the comparison is not "virtual threads vs `ExecutorService`".** `ExecutorService` is an API for submitting tasks; virtual threads are a kind of thread. They combine (`Executors.newVirtualThreadPerTaskExecutor()`). The real choice is between:

| Option | How requests are served |
|---|---|
| **P. Platform-thread pool** (Tomcat's default pool of ~200 threads, or a custom `ThreadPoolExecutor`) | Each request holds one OS thread for its whole life, including while it **waits** for PostgreSQL or Redis. |
| **V. Virtual thread per request** (chosen) | Each request gets a cheap JVM-managed thread. While it waits on I/O, the JVM unmounts it from the OS thread, which serves another request. |
| R. Reactive (WebFlux + R2DBC) | Non-blocking end to end; different programming model. |

**Why V.**
- This service is **I/O-bound**: almost all request time is waiting on the database. That is the workload virtual threads are designed for.
- With P, the maximum number of in-flight requests equals the pool size, and the pool must be sized and tuned (core/max/queue/rejection policy). Under a burst, requests queue or are rejected. V removes the need to tune a *thread* pool and keeps the simple blocking code that `@Transactional`, JPA and JDBC rely on.
- R would give similar scalability but forces a rewrite: `@Transactional` semantics, JPA and the exclusion-constraint handling are all easier to reason about in blocking code, and R2DBC support is less mature than JDBC.
- Enabling it is one property in Spring Boot 3.2+: `spring.threads.virtual.enabled=true`.

**What virtual threads do *not* fix (the honest part).**
- The real bottleneck is the **database connection pool** (HikariCP, e.g. 20 connections). 10,000 concurrent virtual threads would simply queue for 20 connections. So concurrency is bounded deliberately: a small pool, a short `connectionTimeout`, and a `503` with `Retry-After` when the pool is exhausted, instead of letting requests pile up. With a platform pool, the thread limit gave us this back-pressure implicitly; with V we must provide it explicitly.
- They do not help **CPU-bound** work. The scheduling logic is cheap, so this does not matter here.
- **Pinning:** in JDK 21 a virtual thread blocked inside a `synchronized` block (or native call) pins its carrier thread. The JDBC driver and libraries must be checked, and our own code avoids `synchronized` around I/O. This is mitigated in newer JDKs.
- **Debugging:** thread dumps look different (`jcmd <pid> Thread.dump_to_file`), and `ThreadLocal`-based context (such as the logging MDC) is per virtual thread and must be set per request.

**Where I would still use an `ExecutorService`:** bounded background work such as the idempotency-key clean-up job (a `ScheduledExecutorService`), and any CPU-bound task, where the thread count should match the cores.

**Not benchmarked.** `spring.threads.virtual.enabled` is a one-line switch, so comparing virtual threads with a platform-thread pool under load is easy to do, but this version has not done that comparison. The choice rests on the reasoning above, not on measurements.

- **Revisit when:** a dependency pins threads badly, or end-to-end non-blocking is required.

## D11 – Idempotency: a PostgreSQL table, claimed with one atomic statement

- **Decision:** the `idempotency_key` table in PostgreSQL, keyed by `(customer_id, key)`. A request **claims** its key with `INSERT ... ON CONFLICT DO NOTHING`; the number of rows inserted (1 or 0) says who is first. The outcome is stored **by reference**: a success points at its appointment, a business failure keeps its error code and detail. A successful booking marks its key complete **in the same transaction** as the appointment insert.
- **Alternatives:** Redis; a unique-constraint insert that is allowed to fail; storing the whole response body.
- **Why:**
  - The record must be durable and take part in the booking transaction. Redis could lose it (eviction, restart) and cannot commit atomically with the appointment.
  - `ON CONFLICT DO NOTHING` needs no exception: a failed insert aborts a PostgreSQL transaction, which would make the "who is first" check itself fragile.
  - Storing a reference instead of a response copy means no JSON is serialised in the service layer and the data is never duplicated. The price: replaying a success returns the appointment **as it is now** (for example `CANCELLED` if it was cancelled since), not a frozen copy.
  - Completing the key in the booking transaction means a slow request whose claim was taken over fails its own `complete` and rolls back, so it cannot create a second appointment.
- **Crash safety:** an unfinished claim older than 30 seconds is presumed abandoned and can be taken over; finished records expire after 24 hours. Validation errors (400, 403, 404, 422) are not stored and give the key back, so a corrected request can reuse it; only the business conflicts (`SLOT_UNAVAILABLE`, `VEHICLE_ALREADY_BOOKED`) are stored and replayed.
- **Trade-offs:** an extra table and a clean-up of expired rows (not implemented yet; expired rows are replaced when their key is used again); one more write per booking.

## D12 – Observability: correlation-id logs and Micrometer metrics (Prometheus)

- **Decision:** every request has a correlation id (response header, `meta.correlationId`, every log line). Business metrics (`scheduler.bookings` by outcome, `scheduler.booking.duration`, `scheduler.booking.conflicts` by kind) and the platform metrics that Spring Boot adds (HTTP, connection pool, JVM) are exposed at `/actuator/prometheus`. Liveness and readiness probes are exposed too.
- **Alternatives:** vendor agents; plain logs only; OpenTelemetry tracing.
- **Why:** vendor-neutral and no extra infrastructure. The conflict-kind counter shows exactly the contention problem that the advisory lock solves (D18), so the next such problem would be visible in production too. Tag values are a fixed small set, so cardinality stays low.
- **Not done:** distributed tracing, JSON logs, dashboards and alerts. With one deployable service, traces would add little yet.
- **Trade-off and security:** the endpoints are open in this demo; production needs a separate management port or authentication.

## D13 – Packaging and runtime: Docker Compose for the database, a container image for the service

- **Decision:** `docker compose up -d` starts the PostgreSQL the service needs. The service itself runs from Maven, the IDE, or the image that CI publishes (D16).
- **Alternatives:** manual installs, Kubernetes manifests.
- **Why:** one command for the only dependency, and the same container image that CI tested.
- **Trade-offs:** not a production deployment descriptor.

## D14 – Deployment shape: modular monolith (not microservices)

- **Alternatives:** microservices (e.g. separate Scheduling, Catalog, Customer services), serverless functions.
- **Why:** the scope is one cohesive capability with one hard invariant (no double booking). That invariant is enforced by **one database transaction and constraint**. Splitting bookings, resources and customers into services would turn it into a distributed transaction (saga, compensation, eventual consistency) to protect an invariant that a single PostgreSQL constraint gives us for free. It would add network hops, deployment and observability overhead, and more failure modes, with no scaling benefit at this size.
- **How the design stays split-ready:** the service classes are grouped by capability (`CatalogService`, `CustomerService`, `AvailabilityService`, later the booking services) and talk to each other only through those services, never through another capability's repository. Splitting later means moving a capability's controller, service and repository together. Those dependency rules are checked by architecture tests *(approved differentiator)*. Trade-off of the layer-first layout: the capability boundary is a naming and test convention rather than a package boundary.
- **Trade-offs:** one deployable means the whole service scales and releases together, and a bug in one module can affect all.
- **Revisit when:** teams need independent release cycles, or a module has very different scaling needs (for example availability reads at much higher volume than bookings). The natural first cut is a read-only availability service.

## D15 – Error handling and response envelope: `ApiResponse<T>` + one `@RestControllerAdvice`

- **Alternatives:** RFC 7807 problem details (`application/problem+json`) with plain DTOs on success, `try/catch` in each controller, `Result`/`Either` objects returned by services, framework default error pages.
- **Decision:** every endpoint, success or failure, answers with the same generic envelope `ApiResponse<T>` (`success`, `data`, `error`, `meta`), where `T` is the endpoint's response DTO. Business failures are **unchecked custom exceptions** thrown from the service layer (so `@Transactional` rolls back by default); a single `GlobalExceptionHandler` translates all of them, and the standard Spring MVC exceptions, into the same envelope.
- **Why:**
  - A client parses one shape. A typed client can model `ApiResponse<AvailabilityResponse>` once and reuse it; errors are not a second format.
  - The controller signature states the contract: `ResponseEntity<ApiResponse<AvailabilityResponse>>`.
  - `meta.correlationId` ties every response, including successes, to the server log line.
  - Controllers contain no error handling, and no layer leaks stack traces, SQL or class names.
- **What it costs, honestly:**
  - RFC 7807 is a standard with tool and client-library support; the envelope is our own convention. To limit that cost, the error member reuses the RFC's `title` and `detail` names, so migrating is a small change.
  - `success` duplicates what the HTTP status already says. The HTTP status is still set correctly and is the source of truth.
  - Wrapping every success adds a few bytes and one level of nesting.
- **Trade-offs:** exceptions as control flow cost a little performance (negligible here), and the handler is a central file that must stay in sync with the exception hierarchy. One test per mapping prevents drift (`AvailabilityControllerTest`, `GlobalExceptionHandlerTest`).
- Details: `01-system-design.md`, section 5b.

## D17 – Lombok for constructors and entity accessors

- **Decision:** Lombok removes two kinds of boilerplate. `@RequiredArgsConstructor(access = AccessLevel.PACKAGE)` replaces the hand-written constructors that exist only to inject dependencies (services, controllers). `@Data` replaces the hand-written getters (and adds setters, `equals`, `hashCode`, `toString`) on the JPA entities, together with `@NoArgsConstructor(access = PROTECTED)` for Hibernate. Records, which already have all of this, do not use Lombok.
- **Why:** less repetitive code to read and maintain, and a widely accepted convention in Spring teams. The package-private constructor access is kept, so tests in the same package can still build a service with `new` and no Spring.
- **Alternatives:** hand-written constructors and getters (my first choice: no build-time tooling, nothing hidden), or Java records everywhere (impossible for entities).
- **Risks I accepted, and how each is handled:**
  - *`@Data` on JPA entities* generates `toString`, `equals` and `hashCode` from every field. Lazy collections (`DealershipEntity.workingHours`, `TechnicianEntity.qualifiedFor`) would throw `LazyInitializationException` as soon as an entity is logged outside its transaction, so both fields are marked `@ToString.Exclude` and `@EqualsAndHashCode.Exclude`. `EntityLazyCollectionsIT` fails if that is ever removed.
  - *Public setters* weaken the encapsulation the read-only entities had. They are not used by the read side; as the write side arrives, mutation will go through small domain methods rather than setters.
  - *`equals`/`hashCode` over all fields* is not the ideal identity for an entity (a new entity has a `null` id). Entities are never put in sets or compared by the application, so this is accepted, not relied on.
  - *Build tooling:* Lombok runs as an annotation processor, configured explicitly in `maven-compiler-plugin` (so it keeps working on newer JDKs, where implicit processors are being phased out), and excluded from the runnable jar. IDEs need annotation processing enabled.
  - *Coverage:* `lombok.config` sets `lombok.addLombokGeneratedAnnotation = true`, which makes JaCoCo ignore generated code. This is standard practice, but it shrinks the denominator: line coverage went from 89.6% to 98.6% mainly because 75 lines of unused generated getters stopped being counted, not because more code is tested.
- **Revisit when:** the team prefers no code generation, or entities gain real behaviour that generated `equals`/`setters` would undermine.

## D18 – Serialising same-day bookings with a PostgreSQL advisory lock

- **Problem (measured):** exclusion constraints alone give the right answer but, under contention, concurrent inserts deadlock on each other's uncommitted rows, and each deadlock is resolved only after `deadlock_timeout` (1 s). 12 requests racing for one slot took about 38 s, with 177 of 199 lost attempts being deadlock victims.
- **Decision:** the booking transaction first takes `pg_advisory_xact_lock(dealershipId * 100000 + localDayNumber)`. Bookings for the same dealership and day wait for each other for a few milliseconds instead of deadlocking; the lock is released automatically at commit or rollback.
- **Alternatives:**
  - *Lower `deadlock_timeout`* (database setting): hides the cost rather than removing the deadlocks, and is not under the application's control on a managed database.
  - *`SELECT ... FOR UPDATE` on the bay and technician rows in id order*: portable, but locks more rows for longer and needs the same care to avoid deadlocks.
  - *`SERIALIZABLE` isolation with retry*: retries everywhere and more aborts.
  - *Retry only*: what we had; correct but slow.
  - *Queue per key (for example a Kafka partition per dealership-day)*: scales further, but adds infrastructure this problem does not need.
- **Why this one:** it removes the cause (concurrent conflicting inserts) rather than the symptom, costs one statement, and keeps the constraints as the final guard, so a bug in the lock can only cost speed, never correctness.
- **Trade-offs:** bookings for one dealership and day are serialised (each holds the lock for a very short transaction, so this is far from a bottleneck at the scale of a service department); the key is a hash-like number, and a collision between two different days would only cause an unnecessary wait; the mechanism is PostgreSQL-specific.
- **Revisit when:** a single dealership-day needs more than a few hundred bookings per second; the lock can then be narrowed to the bay or the technician.
