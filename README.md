# Keyloop Service Scheduler

An appointment scheduler for dealership service departments (Keyloop technical assessment, **Scenario A: the Unified Service Scheduler**, backend track).

It books a **service bay** and a **qualified technician** for a vehicle at a requested time, and guarantees that no bay, technician or vehicle is ever booked twice for overlapping times, **even when many requests arrive at once**.

| Requirement of the brief | Where it is met |
|---|---|
| 1. Resource-constrained booking (vehicle, service type, dealership, desired time) | `POST /api/v1/appointments` |
| 2. Real-time availability check of a bay **and** a qualified technician for the whole service duration | `GET /api/v1/availability`, and the same check (backed by database constraints) inside every booking |
| 3. A persistent appointment linking customer, vehicle, technician and bay | table `appointment`, readable with `GET /api/v1/appointments/{id}` |

| Endpoint | Status |
|---|---|
| `GET /api/v1/availability` | implemented |
| `POST /api/v1/appointments` | implemented |
| `GET /api/v1/appointments/{id}` | implemented |
| `POST /api/v1/appointments/{id}/cancel` | designed in [docs/04-api-design.md](docs/04-api-design.md), **not implemented** (outside the three requirements) |

## Contents

- [Quick start](#quick-start)
- [Try the API](#try-the-api)
- [API contract and Swagger UI](#api-contract-and-swagger-ui)
- [Observability](#observability)
- [Design in one page](#design-in-one-page)
- [Testing strategy](#testing-strategy)
- [CI and container image](#ci-and-container-image)
- [Project structure](#project-structure)
- [IntelliJ IDEA](#intellij-idea)
- [AI Collaboration Narrative](#ai-collaboration-narrative)
- [Known limitations and future work](#known-limitations-and-future-work)
- [Documentation](#documentation)

## Quick start

Requirements: **JDK 21** and **Docker** (the component tests start PostgreSQL with Testcontainers).

```
docker compose up -d          # PostgreSQL 16 for local runs
./mvnw verify                 # build, run unit and component tests, coverage report in target/site/jacoco
./mvnw spring-boot:run        # start the service on http://localhost:8080
```

No Maven installed, or `./mvnw` fails to download it? Any Maven 3.9+ works, and so does the bundled Maven of IntelliJ IDEA.

Run only the fast tests (no Docker needed): `./mvnw test`.

Run the published container image instead of Maven (CI pushes it to GitHub Container Registry on every push to `main` and `feature/**`; `latest` is the `main` branch, and the package is private while the repository is, so `docker login ghcr.io` first):

```
docker run --rm -p 8080:8080 -e DB_URL=jdbc:postgresql://host.docker.internal:5432/scheduler \
  ghcr.io/huymessi2706/keyloop-service-scheduler:latest
```

The database schema and sample data are created automatically at startup (Flyway).

## Try the API

The sample data has two dealerships: **1** (Saigon, UTC+7, open Monday to Saturday 08:00-17:00) and **2** (Mumbai, UTC+5:30, Monday to Friday). Service types: **1** oil change (45 min), **2** full service (90 min + 15 min bay buffer), **3** wheel alignment (60 min + 15 min). Customer **1** owns vehicles **1** and **2**, customer **2** owns vehicle **3**, customer **3** owns vehicle **4**. A test (`SeedDataIT`) keeps these ids true.

```bash
DATE=$(date -d "next monday" +%F)      # any Monday-Saturday within the next 90 days works for Saigon

# 1. Which start times are free? (30 slots on an empty day)
curl -s "http://localhost:8080/api/v1/availability?dealershipId=1&serviceTypeId=2&date=$DATE"

# 2. Book one. The Idempotency-Key makes a retry safe.
curl -s -i -X POST http://localhost:8080/api/v1/appointments \
  -H "Content-Type: application/json" -H "Idempotency-Key: demo-1" \
  -d "{\"customerId\":1,\"vehicleId\":2,\"dealershipId\":1,\"serviceTypeId\":2,\"startAt\":\"${DATE}T09:00:00+07:00\"}"

# 3. Send exactly the same request again: same appointment back, header "Idempotent-Replayed: true", nothing new booked
curl -s -i -X POST http://localhost:8080/api/v1/appointments \
  -H "Content-Type: application/json" -H "Idempotency-Key: demo-1" \
  -d "{\"customerId\":1,\"vehicleId\":2,\"dealershipId\":1,\"serviceTypeId\":2,\"startAt\":\"${DATE}T09:00:00+07:00\"}"

# 4. Read it back (use the id from the response above, or follow the Location header)
curl -s http://localhost:8080/api/v1/appointments/<id>

# 5. Some refusals. Each has a stable error code in the body.
#    same key, different request        -> 422 IDEMPOTENCY_KEY_REUSED
curl -s -X POST http://localhost:8080/api/v1/appointments -H "Content-Type: application/json" -H "Idempotency-Key: demo-1" \
  -d "{\"customerId\":1,\"vehicleId\":2,\"dealershipId\":1,\"serviceTypeId\":2,\"startAt\":\"${DATE}T13:00:00+07:00\"}"
#    someone else's vehicle (vehicle 3 is customer 2's) -> 403 VEHICLE_NOT_OWNED
curl -s -X POST http://localhost:8080/api/v1/appointments -H "Content-Type: application/json" -H "Idempotency-Key: demo-2" \
  -d "{\"customerId\":1,\"vehicleId\":3,\"dealershipId\":1,\"serviceTypeId\":2,\"startAt\":\"${DATE}T09:00:00+07:00\"}"
#    not on a 15-minute boundary         -> 422 INVALID_BOOKING_REQUEST
curl -s -X POST http://localhost:8080/api/v1/appointments -H "Content-Type: application/json" -H "Idempotency-Key: demo-3" \
  -d "{\"customerId\":1,\"vehicleId\":1,\"dealershipId\":1,\"serviceTypeId\":2,\"startAt\":\"${DATE}T09:10:00+07:00\"}"
```

All of these (and a few more) are also in [docs/requests.http](docs/requests.http) for the IntelliJ HTTP client.

Every response has the same shape, success or failure:

```json
{ "success": true,  "data": { ... },  "meta": { "correlationId": "...", "timestamp": "..." } }
{ "success": false, "error": { "code": "SLOT_UNAVAILABLE", "title": "...", "detail": "...", "path": "..." }, "meta": { ... } }
```

## API contract and Swagger UI

- **Swagger UI:** http://localhost:8080/swagger-ui.html (try the calls from the browser)
- **OpenAPI document:** http://localhost:8080/v3/api-docs (JSON) and `/v3/api-docs.yaml`
- **Committed copy:** [docs/openapi.yaml](docs/openapi.yaml). It is generated from the code, and `OpenApiContractIT` fails when the committed copy is out of date, so it cannot drift. To refresh it after an intentional API change: `./mvnw verify -Dit.test=OpenApiContractIT -Dopenapi.update=true`.

## Observability

| What | Where |
|---|---|
| **Correlation id** | every request gets one (or reuses a safe `X-Correlation-Id` sent by the client); it is in the response header, in `meta.correlationId`, and in every log line as `[<id>]` |
| **Business metrics** | `scheduler_bookings_total{outcome=...}` (created, replayed, slot_unavailable, vehicle_already_booked, invalid_booking_request, ...), `scheduler_booking_duration_seconds`, and `scheduler_booking_conflicts_total{kind=bay\|technician\|vehicle\|transient}`, which shows how often concurrent requests collide |
| **Platform metrics** | HTTP latency and counts (`http_server_requests_*`), the connection pool (`hikaricp_*`), JVM and GC, all from Spring Boot Actuator |
| **Endpoints** | `/actuator/prometheus` (scrape target), `/actuator/metrics`, `/actuator/health/liveness`, `/actuator/health/readiness` |

Metrics and health are open on this demo; in production they belong on a separate management port behind authentication. Distributed tracing is future work.

## Design in one page

- **Layers:** `controller -> service -> repository`, with request/response DTOs in their own packages. Entities (JPA) never leave the service layer; records are used for models and responses. A **modular monolith**, because the one hard invariant is protected by a single database constraint, which microservices would turn into a distributed transaction.
- **No double booking is enforced by PostgreSQL itself:** three **exclusion constraints** (bay, technician, vehicle) refuse overlapping confirmed intervals no matter how many application instances run. The application never relies on "check, then insert".
- **Concurrent requests:** the booking loops over free (bay, technician) pairs, **one short transaction per attempt**, and moves on when the database says someone got there first. A per-dealership-per-day **advisory lock** makes concurrent bookings queue instead of deadlocking (measured: a race of 12 requests took about 38 s before and produced a storm of deadlocks; afterwards there are no deadlocks and the whole 22-test concurrency suite runs in 17 s).
- **Retries are safe:** an `Idempotency-Key` is claimed with one atomic statement; a retry gets the original result, a different request with the same key is refused, and a crashed request's claim is taken over after 30 s.
- **Time zones:** every instant is stored in UTC; each dealership has its own zone, used for working hours, 15-minute alignment and "today".

The reasoning, the alternatives I rejected and their trade-offs are in [docs/01-system-design.md](docs/01-system-design.md) and [docs/02-technology-decisions.md](docs/02-technology-decisions.md).

## Testing strategy

| Level | Naming | Runs with | What it covers |
|---|---|---|---|
| Unit | `*Test` | `mvn test` | Pure business rules (`SlotCalculator`, `BookingRules`, `ResourceMatcher`), the booking orchestration with mocked collaborators, controllers and error handling through `@WebMvcTest` |
| Component | `*IT` | `mvn verify` | The real application against a real PostgreSQL (Testcontainers): HTTP in, SQL out, schema constraints, idempotency, the OpenAPI contract, and **many concurrent requests racing for the same slot** (exactly one wins, no invariant breaks, no deadlock storm) |

Currently **159 unit and 114 component tests**, about 98% line coverage (JaCoCo; code Lombok generates is not counted).

Things worth knowing:
- **Real PostgreSQL, not H2.** The "no double booking" guarantee is a PostgreSQL exclusion constraint, which an in-memory database cannot express.
- **Concurrency is tested for real:** threads released through a start gate so the requests actually collide, then the database is checked for overlapping bookings. Each race must also finish within 10 s, which is what catches a deadlock storm.
- **Time-zone bugs cannot hide:** every test JVM runs in `Pacific/Auckland` (set in `pom.xml`), neither UTC nor a typical developer's zone.
- **Tests were tested.** I deliberately broke the core logic in 9 places (ignoring the bay buffer, treating touching intervals as overlapping, dropping the alignment rule, never completing the idempotency key, ...) and confirmed that tests fail each time.

## CI and container image

GitHub Actions runs `unit tests -> build -> component tests -> publish image`, each stage gating the next, and uploads the reports. The image that is published is built from the jar that was just tested. Details: decision D16 in [docs/02-technology-decisions.md](docs/02-technology-decisions.md).

## Project structure

```
src/main/java/com/keyloop/scheduler
  controller/     HTTP adapters
  dto/request/    request DTOs      dto/response/  response DTOs and the ApiResponse<T> envelope
  service/        business rules    repository/    Spring Data JPA repositories
  entity/         JPA entities      mapper/        entity -> model record conversion
  model/          domain records    exception/     error codes, exceptions, GlobalExceptionHandler
  config/         configuration     common/web/    correlation id filter
src/main/resources/db/migration     Flyway: V1 schema, V2 sample data, V3 idempotency outcome
```

## IntelliJ IDEA

1. **File > Open**, choose the project folder (or `pom.xml`) and open it as a Maven project. IntelliJ imports the dependencies and detects Java 21 from the `pom.xml`.
2. **JDK:** in *File > Project Structure > Project*, pick a JDK 21 (IntelliJ can download Eclipse Temurin 21 for you).
3. **Maven:** in *Settings > Build, Execution, Deployment > Build Tools > Maven*, `Bundled (Maven 3)` works out of the box. If `./mvnw` fails on Windows with a certificate revocation error (`CRYPT_E_REVOCATION_OFFLINE`), keep using the bundled Maven.
4. **Run configurations** are shared in the `.run/` folder and appear in the run dropdown automatically:

| Configuration | What it does | Needs |
|---|---|---|
| `Run (self-contained, Testcontainers)` | Starts the app with a PostgreSQL created on the fly | Docker Desktop running |
| `Run (local PostgreSQL)` | Starts the app against `docker compose up -d` | the compose stack |
| `Unit tests (no Docker)` | `mvn test` | nothing |
| `Unit + component tests (needs Docker)` | `mvn verify` | Docker Desktop running |

5. **Docker:** the green arrow in the gutter of `docker-compose.yml` starts the local stack from the IDE (*Services* tool window).
6. **Lombok:** enable *Settings > Build, Execution, Deployment > Compiler > Annotation Processors > Enable annotation processing* (IntelliJ prompts for it on first import; the Lombok plugin is bundled).
7. Formatting follows `.editorconfig` (UTF-8, LF, 4 spaces); IntelliJ applies it automatically.

## AI Collaboration Narrative

I used **Claude Code** (Anthropic's AI coding agent) as the main collaborator for design, code, tests and documentation. This section says how I steered it, how I checked its work, and what went wrong on the way. The evidence is in the repository: the commit history, the decision records in `docs/02-technology-decisions.md`, and the names of the tests.

### 1. How I guided the AI

- **I set the goals and the constraints; the AI proposed and built within them.** I chose Scenario A on the backend, Java with Spring, a controller-service-repository structure, PostgreSQL, and a modular monolith rather than microservices. Later I decided on JPA entities (records only for models and responses), Lombok, one `ApiResponse<T>` envelope for success and errors, and layer-first packages.
- **Design before code, and every choice written down with its alternatives.** Before any code existed the AI produced requirements with 14 explicit assumptions, a system design, a database design and an API contract, plus a decision record (what was chosen, what was rejected, the trade-offs). I reviewed all of it and made changes, for example the error for someone else's vehicle became `403` rather than `422`, and I asked for a written justification of virtual threads versus a thread pool and for a central exception handler to be added.
- **One endpoint at a time, with a hard stop.** For each endpoint the AI implemented and tested it, then stopped. I reviewed before the next one started. Nothing was merged to `main` that I had not looked at.
- **I asked "why" until I could explain it myself.** I questioned structure and naming (why working hours are separate from the dealership, why `TimeWindow` is a record, why entities and records are separate classes, what `sealed interface` buys, why a variable called `busy` holds bookings). Some of those questions led to changes (for example, the dealership now owns its weekly schedule). I also had the AI write private, uncommitted walkthroughs of each endpoint's flow so that I understood the code I am submitting.
- **I kept the AI honest about scope.** When I asked "have we met all the requirements?", the answer was that the three core requirements were met, so the extra endpoints stayed as designs and the unused Redis dependency was removed instead of keeping unfinished work.

### 2. How I verified and refined its output

- **Tests at three levels, against the real database.** Unit tests for the pure rules, mocked orchestration tests, and component tests on a real PostgreSQL (Testcontainers). H2 was rejected because the key guarantee is a PostgreSQL feature.
- **Concurrency tested for real.** Threads are released together, answers are counted (exactly one winner for the last slot, exactly three for three bays), and the database is then checked for overlapping bookings.
- **Mutation checks by hand.** I had the AI break its own logic on purpose, 9 different ways, and kept a change only when the tests caught it.
- **Real runs.** The container was built and driven with `curl` after each endpoint, not only the test suite.
- **Same tools as CI.** After CI caught a problem that passed locally (below), I ran the build with the same Maven version CI uses.
- **A staged pipeline** (unit, build, component, image) and an **OpenAPI contract test** that fails if the committed contract differs from the running code.
- **Re-reading the AI's claims.** Its comments and documents were treated as claims to be checked, not as facts.

### 3. Where the AI was wrong, and how it was caught

| What went wrong | How it was found | Result |
|---|---|---|
| **Concurrency:** the first design relied on the exclusion constraints alone. Answers were correct but a race of 12 requests took about **38 s**: 177 of 199 lost attempts were deadlock victims, each resolved only after PostgreSQL's 1 s `deadlock_timeout` | the concurrency test passed but was far too slow; I had the AI measure the outcomes | a per-dealership-per-day advisory lock; zero deadlocks, the whole concurrency suite runs in 17 s, and a 10 s limit per race now guards it |
| **Time zones:** a Hibernate setting shifted `TIME` columns by the JVM's offset (opening hours `08:00-17:00` read back as `15:00-00:00`) on a machine in UTC+7, while the UTC CI server would not have noticed | a component test compared real values and failed locally | setting removed; all test JVMs now run in `Pacific/Auckland` so this kind of bug fails everywhere |
| **Build:** a duplicate `maven-compiler-plugin` block. Maven 3.9 locally only warned; Maven 3.10 (the wrapper in CI) rejected it | CI went red | merged into one block; builds are now checked with the CI Maven version |
| **A wrong claim in a comment:** two queries "see one consistent snapshot". PostgreSQL's default isolation gives each statement its own | re-reading the code | comment corrected |
| **Wrong tests, not wrong code:** assuming ids follow insertion order, a test VIN with the forbidden letter `I` (the database constraint was right), a wrong JSON path | failing tests | tests fixed |
| **Idempotency design:** first stored a copy of the response JSON | while implementing | redesigned to store a reference to the appointment (migration V3): simpler, no JSON inside the service layer |
| **`@Data` on JPA entities** (my request) would break `toString` and `equals` on lazy collections | the AI flagged it | lazy collections excluded, and a test proves removing the exclusion fails |
| **A process mistake:** one commit was made while a test was failing because of how a command was chained | noticed immediately | re-run, fixed. I also saw one unit test fail once that I could not reproduce in nine later runs; it is not explained |

### 4. Where I corrected or overruled the AI's direction

- I first wanted **Redis** (with a short expiry) for the real-time availability check. The AI explained that a cache can be stale, evicted or down, so only the database may decide a booking; later measurement showed the availability endpoint needs just 7 SQL statements, so I removed Redis altogether.
- I first wanted **optimistic locking** (`@Version`) to prevent double booking. The AI explained that booking *inserts* a row, so two concurrent bookings never touch the same version; PostgreSQL exclusion constraints are used instead and `@Version` is kept for status changes.
- I chose **no microservices**, **JPA entities**, **Lombok**, and the **`ApiResponse` envelope** (replacing RFC 7807 problem details, which was the AI's first suggestion); each choice and its cost is recorded in the decision log.

### 5. What I did and did not do myself

The AI wrote nearly all of the code, tests and documentation. My part was the direction, the constraints, the review gates, every decision above, running and judging the results, and understanding the result well enough to explain and defend it. I would rather say that plainly than overstate it.

### 6. What I would do differently

Measure concurrency behaviour earlier (the deadlock storm should have been predicted from the three constraints); run CI-identical tooling from the first commit; and write the AI notes as I went instead of reconstructing them.

## Known limitations and future work

Designed in the documents but **not implemented**, in the order I would do them:
- `POST /appointments/{id}/cancel` (idempotent, uses the `@Version` column that already exists).
- Cleaning up expired idempotency records (currently replaced when their key is used again).
- An availability cache. It is not needed yet: the endpoint is 7 statements, and a cache would add a stale-read case to a service whose point is correctness. If it becomes necessary, only PostgreSQL may decide a booking.
- Authentication (the customer in the request is treated as the caller's identity), rate limiting, distributed tracing, a transactional outbox for notifications.
- Load testing beyond the concurrency tests, and comparing virtual threads with a platform-thread pool under load.

## Documentation

| Document | Content |
|---|---|
| [docs/00-requirements-and-scenario-choice.md](docs/00-requirements-and-scenario-choice.md) | Why Scenario A, requirements, assumptions |
| [docs/01-system-design.md](docs/01-system-design.md) | Architecture, data flow, concurrency, error handling, observability, how GenAI was used |
| [docs/02-technology-decisions.md](docs/02-technology-decisions.md) | Every technology choice, the alternatives and the trade-offs |
| [docs/03-database-design.md](docs/03-database-design.md) | ERD, schema, constraints |
| [docs/04-api-design.md](docs/04-api-design.md) | REST API contract (the generated contract is [docs/openapi.yaml](docs/openapi.yaml)) |
