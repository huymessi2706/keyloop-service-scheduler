# Keyloop Service Scheduler

Appointment scheduler for dealership service departments (Keyloop technical assessment, **Scenario A**).
It books a **service bay** and a **qualified technician** for a vehicle, and guarantees that no resource is ever double-booked, even under concurrent requests.

> Work in progress. Documentation is written incrementally together with the code.

## Documentation

| Document | Content |
|---|---|
| [docs/00-requirements-and-scenario-choice.md](docs/00-requirements-and-scenario-choice.md) | Why Scenario A, requirements, assumptions |
| [docs/01-system-design.md](docs/01-system-design.md) | Architecture, data flow, concurrency, error handling, observability |
| [docs/02-technology-decisions.md](docs/02-technology-decisions.md) | Every technology choice, alternatives and trade-offs |
| [docs/03-database-design.md](docs/03-database-design.md) | ERD, schema, constraints |
| [docs/04-api-design.md](docs/04-api-design.md) | REST API contract |

## Build, run and test

Requirements: JDK 21 and Docker (tests start PostgreSQL and Redis with Testcontainers).

```
docker compose up -d          # PostgreSQL 16 and Redis 7
./mvnw verify                 # build, run all tests, coverage report in target/site/jacoco
./mvnw spring-boot:run        # start the service on http://localhost:8080
```

## AI Collaboration Narrative

_To be written from the real working log when the implementation is complete._
