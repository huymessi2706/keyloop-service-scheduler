# 02 – Technology Decisions and Trade-offs

<!-- toc -->
## Contents

- [D1 – Language and framework: Java 21 + Spring Boot 3](#d1--language-and-framework-java-21--spring-boot-3)
- [D2 – Architecture: classic 3 layers (controller → service → repository)](#d2--architecture-classic-3-layers-controller--service--repository)
- [D3 – Primary store: PostgreSQL](#d3--primary-store-postgresql)
- [D4 – How to prevent double booking](#d4--how-to-prevent-double-booking)
- [D5 – Cache: Redis (availability reads only)](#d5--cache-redis-availability-reads-only)
- [D6 – Data access: JdbcClient for read models, Spring Data JPA for aggregates](#d6--data-access-jdbcclient-for-read-models-spring-data-jpa-for-aggregates)
- [D7 – Schema migrations: Flyway](#d7--schema-migrations-flyway)
- [D8 – API style: REST + OpenAPI (springdoc)](#d8--api-style-rest--openapi-springdoc)
- [D9 – Testing: JUnit 5, Mockito, Testcontainers (real PostgreSQL)](#d9--testing-junit-5-mockito-testcontainers-real-postgresql)
- [D10 – Concurrency model: virtual threads for request handling (Java 21)](#d10--concurrency-model-virtual-threads-for-request-handling-java-21)
- [D11 – Idempotency store: PostgreSQL table](#d11--idempotency-store-postgresql-table)
- [D12 – Observability: Micrometer + OpenTelemetry + structured logs](#d12--observability-micrometer--opentelemetry--structured-logs)
- [D13 – Packaging and runtime: Docker Compose](#d13--packaging-and-runtime-docker-compose)
- [D14 – Deployment shape: modular monolith (not microservices)](#d14--deployment-shape-modular-monolith-not-microservices)
- [D15 – Error handling: one @RestControllerAdvice + RFC 7807 problem details](#d15--error-handling-one-restcontrolleradvice--rfc-7807-problem-details)
- [D16 – CI/CD: staged GitHub Actions pipeline, image published to GHCR](#d16--cicd-staged-github-actions-pipeline-image-published-to-ghcr)
<!-- /toc -->

Each decision lists the chosen option, the alternatives I considered, why I chose it, what it costs me, and when I would revisit it.

Status: **draft for review**.

## D1 – Language and framework: Java 21 + Spring Boot 3

- **Alternatives:** Kotlin/Spring, Node.js (NestJS), Go, .NET.
- **Why:** mature transaction management (`@Transactional`), first-class JPA/JDBC and PostgreSQL support, strong testing ecosystem (JUnit 5, Mockito, Testcontainers), and it is the stack I can defend most deeply. Java 21 brings virtual threads and records.
- **Trade-offs:** more boilerplate and a slower startup than Go/Node; larger memory footprint.
- **Revisit when:** startup time or memory cost dominates (serverless/scale-to-zero), where native image or another runtime may fit better.

## D2 – Architecture: classic 3 layers (controller → service → repository)

- **Alternatives:** hexagonal/ports-and-adapters, CQRS, a single "fat controller".
- **Why:** the requirement is clear separation of business logic from the web layer; three layers are easy to read, test and review, and map directly to Spring stereotypes. An architecture test (ArchUnit) can enforce the dependency direction *(proposed)*.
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

- **Decision:** A for correctness, plus a bounded retry over candidate pairs in the service. `@Version` is used for status changes (cancel). B/C/D are documented alternatives.
- **Trade-off accepted:** tied to PostgreSQL. I consider that acceptable because correctness of a hard invariant is worth more than portability here.

## D5 – Cache: Redis (availability reads only)

- **Alternatives:** no cache, in-process cache (Caffeine), Memcached, materialised views.
- **Why:** the availability endpoint is read-heavy and expensive to compute. Redis is shared across instances (an in-process cache would give each instance a different view), supports TTL and atomic operations, and lets invalidation be explicit.
- **Why Redis is *not* the source of truth:** a cache can be stale, evicted or down. Using it to *decide* a booking would reintroduce the race condition. It is advisory only; the booking path re-validates in PostgreSQL.
- **Trade-offs:** extra infrastructure and failure mode, eventual consistency (a slot may be shown free for up to the TTL), invalidation complexity.
- **Revisit when:** measurements show PostgreSQL already meets the latency target. I will benchmark with and without the cache and keep Redis only if the numbers justify it *(proposed)*.

## D6 – Data access: `JdbcClient` for read models, Spring Data JPA for aggregates

- **Alternatives:** JPA everywhere, jOOQ, plain `JdbcTemplate`/JDBC, MyBatis.
- **Why:** the read side (reference data lookups, the busy-interval query behind availability) is small, explicit SQL that returns simple records. `JdbcClient` keeps that SQL visible, avoids an entity graph and lazy-loading, and maps straight to immutable records. JPA stays for the **write side** (the `Appointment` aggregate, `@Version` for status changes), where dirty checking and optimistic locking earn their keep. Both share the same `@Transactional` boundaries because Spring exposes the JPA transaction's connection to `JdbcClient`.
- **Trade-offs:** two data-access styles in one code base, and hand-written SQL is not refactoring-safe; the integration tests run every query against real PostgreSQL to compensate.
- **Revisit when:** most queries become complex, where jOOQ gives type-safe SQL.

## D7 – Schema migrations: Flyway

- **Alternatives:** Liquibase, Hibernate `ddl-auto`.
- **Why:** plain, reviewable SQL migrations, including `CREATE EXTENSION btree_gist` and the exclusion constraints, which ORM auto-DDL cannot express. `ddl-auto` is set to `validate`.
- **Trade-offs:** hand-written SQL; rollbacks are manual.

## D8 – API style: REST + OpenAPI (springdoc)

- **Alternatives:** GraphQL, gRPC.
- **Why:** the brief asks for a RESTful API; the resources (appointments, availability) are naturally resources. OpenAPI doubles as the "client contract" the brief allows. Errors use RFC 7807 (`application/problem+json`).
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
- This service is **I/O-bound**: almost all request time is waiting on the database and Redis. That is the workload virtual threads are designed for.
- With P, the maximum number of in-flight requests equals the pool size, and the pool must be sized and tuned (core/max/queue/rejection policy). Under a burst, requests queue or are rejected. V removes the need to tune a *thread* pool and keeps the simple blocking code that `@Transactional`, JPA and JDBC rely on.
- R would give similar scalability but forces a rewrite: `@Transactional` semantics, JPA and the exclusion-constraint handling are all easier to reason about in blocking code, and R2DBC support is less mature than JDBC.
- Enabling it is one property in Spring Boot 3.2+: `spring.threads.virtual.enabled=true`.

**What virtual threads do *not* fix (the honest part).**
- The real bottleneck is the **database connection pool** (HikariCP, e.g. 20 connections). 10,000 concurrent virtual threads would simply queue for 20 connections. So concurrency is bounded deliberately: a small pool, a short `connectionTimeout`, and a `503` with `Retry-After` when the pool is exhausted, instead of letting requests pile up. With a platform pool, the thread limit gave us this back-pressure implicitly; with V we must provide it explicitly.
- They do not help **CPU-bound** work. The scheduling logic is cheap, so this does not matter here.
- **Pinning:** in JDK 21 a virtual thread blocked inside a `synchronized` block (or native call) pins its carrier thread. The JDBC driver and libraries must be checked, and our own code avoids `synchronized` around I/O. This is mitigated in newer JDKs.
- **Debugging:** thread dumps look different (`jcmd <pid> Thread.dump_to_file`), and `ThreadLocal`-based context (such as the logging MDC) is per virtual thread and must be set per request.

**Where I would still use an `ExecutorService`:** bounded background work such as the idempotency-key clean-up job (a `ScheduledExecutorService`), and any CPU-bound task, where the thread count should match the cores.

**Measured, not assumed.** The k6 benchmark (differentiator 3) will include a run with `spring.threads.virtual.enabled=false` (platform pool) versus `true`. If virtual threads do not help at this scale, the README will say so; the flag makes reverting a one-line change.

- **Revisit when:** a dependency pins threads badly, or end-to-end non-blocking is required.

## D11 – Idempotency store: PostgreSQL table

- **Alternatives:** Redis.
- **Why:** the idempotency record must be **durable** and ideally written in the same transaction as the appointment. Redis could lose it (eviction, restart) and cannot take part in the database transaction.
- **Trade-offs:** extra table and clean-up job for expired keys.

## D12 – Observability: Micrometer + OpenTelemetry + structured logs

- **Alternatives:** vendor agents, plain text logs only.
- **Why:** vendor-neutral standards; works with Prometheus/Grafana locally through Docker Compose.
- **Trade-offs:** setup effort; sampling and cardinality need discipline.

## D13 – Packaging and runtime: Docker Compose

- **Alternatives:** manual installs, Kubernetes manifests.
- **Why:** one command starts PostgreSQL, Redis and the service for reviewers.
- **Trade-offs:** not a production deployment descriptor.

## D14 – Deployment shape: modular monolith (not microservices)

- **Alternatives:** microservices (e.g. separate Scheduling, Catalog, Customer services), serverless functions.
- **Why:** the scope is one cohesive capability with one hard invariant (no double booking). That invariant is enforced by **one database transaction and constraint**. Splitting bookings, resources and customers into services would turn it into a distributed transaction (saga, compensation, eventual consistency) to protect an invariant that a single PostgreSQL constraint gives us for free. It would add network hops, deployment and observability overhead, and more failure modes, with no scaling benefit at this size.
- **How the design stays split-ready:** the code is organised in modules with clear boundaries (`catalog`, `scheduling`, `customer`), each with its own controller/service/repository packages, and modules talk through service interfaces, not each other's repositories. The 3-layer rule and the module boundaries are checked by architecture tests *(approved differentiator)*.
- **Trade-offs:** one deployable means the whole service scales and releases together, and a bug in one module can affect all.
- **Revisit when:** teams need independent release cycles, or a module has very different scaling needs (for example availability reads at much higher volume than bookings). The natural first cut is a read-only availability service.

## D15 – Error handling: one `@RestControllerAdvice` + RFC 7807 problem details

- **Alternatives:** `try/catch` in each controller, returning `Result`/`Either` objects from services, framework default error pages.
- **Why:** business failures are **unchecked custom exceptions** thrown from the service layer (this also makes `@Transactional` roll back by default). A single `GlobalExceptionHandler` translates every exception into one consistent response, so controllers stay free of error handling and no layer leaks stack traces or SQL. RFC 7807 (`application/problem+json`, Spring's `ProblemDetail`) is a standard clients can rely on.
- **Trade-offs:** exceptions as control flow cost a little performance (negligible here) and the handler becomes a central file that must be kept in sync with the exception hierarchy. A test per mapping prevents drift.
- Details: `01-system-design.md`, section 5b.

## D16 – CI/CD: staged GitHub Actions pipeline, image published to GHCR

- **Pipeline:** `unit tests` → `build` → `component tests` → `publish image`. Each stage runs only if the previous one passed.
  - **Unit tests** (`*Test`, `mvn test`): no Docker, no database; includes the `@WebMvcTest` slice tests. Fast feedback.
  - **Build:** one `mvn package` produces the jar, uploaded as an artifact.
  - **Component tests** (`*IT`, `mvn verify`, Failsafe): the real application against real PostgreSQL and Redis through Testcontainers. Coverage data from the unit stage is downloaded first, so the final JaCoCo report covers both levels.
  - **Publish image:** the jar built in stage 2 (the artifact that was tested) is copied into a small runtime image and pushed to `ghcr.io`, tagged with the commit SHA, the branch name, and `latest` on the default branch. Not run for pull requests.
- **Why this split:** surefire and failsafe separate fast tests from slow ones by naming convention, so a developer can run `mvn test` in seconds and CI can fail early and cheaply. Building once and **promoting the same jar** to the image avoids "it passed in CI but the image is different".
- **Why GHCR:** authenticates with the built-in `GITHUB_TOKEN`, so no secret to manage, and the package inherits the repository's visibility.
- **Alternatives:** Docker Hub (needs a stored credential and is rate limited), a multi-stage Dockerfile that compiles inside the image (self-contained but rebuilds what was already tested), Jib (no Dockerfile, but less transparent).
- **Trade-offs:** component tests need Docker-in-runner (available on `ubuntu-latest`); the image build depends on the artifact hand-off between jobs; a single Dockerfile base-image tag is unpinned by digest (acceptable here, a production setup would pin it).

