# Keyloop Service Scheduler

Appointment scheduler for dealership service departments (Keyloop technical assessment, **Scenario A**).
It books a **service bay** and a **qualified technician** for a vehicle, and guarantees that no resource is ever double-booked, even under concurrent requests.

> Work in progress, built one endpoint at a time, each with its tests. Documentation is written together with the code.

| Endpoint | Status |
|---|---|
| `GET /api/v1/availability` | implemented |
| `POST /api/v1/appointments` | implemented |
| `GET /api/v1/appointments/{id}` | implemented |
| `POST /api/v1/appointments/{id}/cancel` | planned |

## Documentation

| Document | Content |
|---|---|
| [docs/00-requirements-and-scenario-choice.md](docs/00-requirements-and-scenario-choice.md) | Why Scenario A, requirements, assumptions |
| [docs/01-system-design.md](docs/01-system-design.md) | Architecture, data flow, concurrency, error handling, observability |
| [docs/02-technology-decisions.md](docs/02-technology-decisions.md) | Every technology choice, alternatives and trade-offs |
| [docs/03-database-design.md](docs/03-database-design.md) | ERD, schema, constraints |
| [docs/04-api-design.md](docs/04-api-design.md) | REST API contract |

## Build, run and test

Requirements: JDK 21 and Docker (component tests start PostgreSQL and Redis with Testcontainers).

```
docker compose up -d          # PostgreSQL 16 and Redis 7 for local runs
./mvnw test                   # unit tests only: fast, no Docker needed
./mvnw verify                 # unit + component tests, coverage report in target/site/jacoco
./mvnw spring-boot:run        # start the service on http://localhost:8080
```

Try it (the seed data has two dealerships, ids 1 and 2, and service types 1 to 3):

```
curl "http://localhost:8080/api/v1/availability?dealershipId=1&serviceTypeId=2&date=2026-12-21"
```

### Run the container image

CI publishes the image to GitHub Container Registry on every push to `main` and `feature/**`:

```
docker run --rm -p 8080:8080 -e DB_URL=jdbc:postgresql://host.docker.internal:5432/scheduler \
  -e REDIS_HOST=host.docker.internal ghcr.io/huymessi2706/keyloop-service-scheduler:latest
```

## Project structure

```
src/main/java/com/keyloop/scheduler
  controller/     HTTP adapters
  dto/request/    request DTOs      dto/response/  response DTOs and the ApiResponse<T> envelope
  service/        business rules    repository/    Spring Data JPA repositories
  entity/         JPA entities      mapper/        entity -> model record conversion
  model/          domain records    exception/     error codes, exceptions, GlobalExceptionHandler
  config/         configuration     common/web/    correlation id filter
```

Every response uses one envelope, `{ "success", "data", "error", "meta" }` (see [docs/01-system-design.md](docs/01-system-design.md) section 5b).

## IntelliJ IDEA

1. **File > Open**, choose the project folder (or `pom.xml`) and open it as a Maven project. IntelliJ imports the dependencies and detects Java 21 from the `pom.xml`.
2. **JDK:** in *File > Project Structure > Project*, pick a JDK 21 (IntelliJ can download Eclipse Temurin 21 for you).
3. **Maven:** in *Settings > Build, Execution, Deployment > Build Tools > Maven*, `Bundled (Maven 3)` works out of the box. If `./mvnw` fails on Windows with a certificate revocation error (`CRYPT_E_REVOCATION_OFFLINE`), keep using the bundled Maven.
4. **Run configurations** are shared in the `.run/` folder and appear in the run dropdown automatically:

| Configuration | What it does | Needs |
|---|---|---|
| `Run (self-contained, Testcontainers)` | Starts the app with PostgreSQL and Redis created on the fly | Docker Desktop running |
| `Run (local PostgreSQL and Redis)` | Starts the app against `docker compose up -d` | the compose stack |
| `Unit tests (no Docker)` | `mvn test` | nothing |
| `Unit + component tests (needs Docker)` | `mvn verify` | Docker Desktop running |

5. **Docker:** the green arrow in the gutter of `docker-compose.yml` starts the local stack from the IDE (*Services* tool window).
6. **Lombok:** enable *Settings > Build, Execution, Deployment > Compiler > Annotation Processors > Enable annotation processing* (IntelliJ prompts for it on first import; the Lombok plugin is bundled).
7. Formatting follows `.editorconfig` (UTF-8, LF, 4 spaces); IntelliJ applies it automatically.

## Testing strategy

| Level | Naming | Runs with | What it covers |
|---|---|---|---|
| Unit | `*Test` | `mvn test` | Pure business rules (`SlotCalculator`), services with mocked collaborators, controller + error handling through `@WebMvcTest` |
| Component | `*IT` | `mvn verify` | The real application against real PostgreSQL and Redis (Testcontainers): HTTP in, SQL out, schema constraints, idempotency, and many concurrent requests racing for the same slot (exactly one wins, no invariant breaks, no deadlock storm) |

All tests run in a JVM whose time zone is `Pacific/Auckland` (set in `pom.xml`), so a bug that depends on the machine's time zone shows up everywhere, not only on one laptop.

The component tests use real PostgreSQL on purpose: the "no double booking" guarantee is a PostgreSQL exclusion constraint, which an in-memory database such as H2 cannot express.

## CI

GitHub Actions runs `unit tests` → `build` → `component tests` → `publish image`, each stage gating the next (see [docs/02-technology-decisions.md](docs/02-technology-decisions.md), decision D16).

## AI Collaboration Narrative

_To be written from the real working log when the implementation is complete._
