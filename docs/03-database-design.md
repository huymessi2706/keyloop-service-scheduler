# 03 – Database Design (PostgreSQL 16)

Status: **draft for review**. The DDL here becomes Flyway migration `V1__schema.sql`; seed data becomes `V2__seed.sql`.

<!-- toc -->
## Contents

- [1. Entity-relationship diagram](#1-entity-relationship-diagram)
- [2. Schema (DDL)](#2-schema-ddl)
- [3. Design decisions and why](#3-design-decisions-and-why)
- [4. Conflict handling contract (database → application)](#4-conflict-handling-contract-database--application)
- [5. Access patterns and indexes](#5-access-patterns-and-indexes)
- [6. What the database does **not** enforce (done in the service layer)](#6-what-the-database-does-not-enforce-done-in-the-service-layer)
- [7. Seed data (V2__seed.sql, for local runs and tests)](#7-seed-data-v2__seedsql-for-local-runs-and-tests)
- [8. Open points for your review](#8-open-points-for-your-review)
- [9. Entity mapping (ORM)](#9-entity-mapping-orm)
<!-- /toc -->

## 1. Entity-relationship diagram

```mermaid
erDiagram
    DEALERSHIP ||--o{ DEALERSHIP_WORKING_HOURS : "opens"
    DEALERSHIP ||--o{ SERVICE_BAY : "has"
    DEALERSHIP ||--o{ TECHNICIAN : "employs"
    BAY_TYPE ||--o{ SERVICE_BAY : "classifies"
    BAY_TYPE ||--o{ SERVICE_TYPE : "required by"
    SERVICE_TYPE ||--o{ TECHNICIAN_QUALIFICATION : "needs"
    TECHNICIAN ||--o{ TECHNICIAN_QUALIFICATION : "holds"
    CUSTOMER ||--o{ VEHICLE : "owns"
    CUSTOMER ||--o{ APPOINTMENT : "books"
    VEHICLE ||--o{ APPOINTMENT : "serviced in"
    DEALERSHIP ||--o{ APPOINTMENT : "hosts"
    SERVICE_TYPE ||--o{ APPOINTMENT : "of type"
    SERVICE_BAY ||--o{ APPOINTMENT : "occupied by"
    TECHNICIAN ||--o{ APPOINTMENT : "assigned to"
    CUSTOMER ||--o{ IDEMPOTENCY_KEY : "scopes"
    APPOINTMENT ||--o| IDEMPOTENCY_KEY : "result of"
```

## 2. Schema (DDL)

```sql
CREATE EXTENSION IF NOT EXISTS btree_gist;   -- lets "id WITH =" and "range WITH &&" share one GiST index

-- ---------- reference data ----------
CREATE TABLE dealership (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name        TEXT        NOT NULL,
    time_zone   TEXT        NOT NULL,                      -- IANA id, validated in the service (A5)
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE dealership_working_hours (
    dealership_id BIGINT   NOT NULL REFERENCES dealership(id),
    day_of_week   SMALLINT NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),   -- ISO: 1 = Monday
    open_time     TIME     NOT NULL,
    close_time    TIME     NOT NULL,
    PRIMARY KEY (dealership_id, day_of_week),
    CHECK (open_time < close_time)                                          -- same-day hours only (A6)
);

CREATE TABLE bay_type (
    id    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code  TEXT NOT NULL UNIQUE,                            -- GENERAL, ALIGNMENT, ...
    name  TEXT NOT NULL
);

CREATE TABLE service_type (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code                TEXT    NOT NULL UNIQUE,
    name                TEXT    NOT NULL,
    duration_minutes    INT     NOT NULL CHECK (duration_minutes > 0),
    buffer_minutes      INT     NOT NULL DEFAULT 0 CHECK (buffer_minutes >= 0),   -- extends the bay only (A2)
    required_bay_type_id BIGINT NOT NULL REFERENCES bay_type(id)                  -- (A4)
);

CREATE TABLE service_bay (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dealership_id BIGINT  NOT NULL REFERENCES dealership(id),
    bay_type_id   BIGINT  NOT NULL REFERENCES bay_type(id),
    name          TEXT    NOT NULL,
    active        BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE (dealership_id, name),
    UNIQUE (id, dealership_id)                              -- target for the composite FK from appointment
);

CREATE TABLE technician (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dealership_id BIGINT  NOT NULL REFERENCES dealership(id),
    full_name     TEXT    NOT NULL,
    active        BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE (id, dealership_id)
);

CREATE TABLE technician_qualification (                     -- (A3)
    technician_id   BIGINT NOT NULL REFERENCES technician(id),
    service_type_id BIGINT NOT NULL REFERENCES service_type(id),
    PRIMARY KEY (technician_id, service_type_id)
);

-- ---------- customers ----------
CREATE TABLE customer (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    full_name  TEXT NOT NULL,
    email      TEXT NOT NULL UNIQUE,
    phone      TEXT
);

CREATE TABLE vehicle (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id BIGINT   NOT NULL REFERENCES customer(id),
    vin         CHAR(17) NOT NULL UNIQUE CHECK (vin ~ '^[A-HJ-NPR-Z0-9]{17}$'),   -- VINs never contain I, O, Q
    make        TEXT     NOT NULL,
    model       TEXT     NOT NULL,
    model_year  SMALLINT
);
CREATE INDEX idx_vehicle_customer ON vehicle(customer_id);

-- ---------- appointments ----------
CREATE TABLE appointment (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),   -- non-enumerable public id
    customer_id     BIGINT      NOT NULL REFERENCES customer(id),
    vehicle_id      BIGINT      NOT NULL REFERENCES vehicle(id),
    dealership_id   BIGINT      NOT NULL REFERENCES dealership(id),
    service_type_id BIGINT      NOT NULL REFERENCES service_type(id),
    service_bay_id  BIGINT      NOT NULL,
    technician_id   BIGINT      NOT NULL,
    start_at        TIMESTAMPTZ NOT NULL,
    end_at          TIMESTAMPTZ NOT NULL,        -- start + duration: technician and vehicle are busy until here
    bay_release_at  TIMESTAMPTZ NOT NULL,        -- end + buffer: the bay is busy until here (A2)
    status          TEXT        NOT NULL DEFAULT 'CONFIRMED' CHECK (status IN ('CONFIRMED', 'CANCELLED')),
    version         BIGINT      NOT NULL DEFAULT 0,                      -- JPA @Version for status changes
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_appointment_interval  CHECK (end_at > start_at AND bay_release_at >= end_at),

    -- the bay and technician must belong to the appointment's dealership
    CONSTRAINT fk_appointment_bay_dealership
        FOREIGN KEY (service_bay_id, dealership_id) REFERENCES service_bay (id, dealership_id),
    CONSTRAINT fk_appointment_tech_dealership
        FOREIGN KEY (technician_id, dealership_id) REFERENCES technician (id, dealership_id),
    -- the technician must be qualified for the service type
    CONSTRAINT fk_appointment_tech_qualified
        FOREIGN KEY (technician_id, service_type_id) REFERENCES technician_qualification (technician_id, service_type_id),

    -- THE invariants: no overlapping CONFIRMED intervals per resource  [half-open ranges, A8]
    CONSTRAINT ex_appointment_bay_no_overlap
        EXCLUDE USING gist (service_bay_id WITH =, tstzrange(start_at, bay_release_at, '[)') WITH &&)
        WHERE (status = 'CONFIRMED'),
    CONSTRAINT ex_appointment_technician_no_overlap
        EXCLUDE USING gist (technician_id WITH =, tstzrange(start_at, end_at, '[)') WITH &&)
        WHERE (status = 'CONFIRMED'),
    CONSTRAINT ex_appointment_vehicle_no_overlap                                   -- (A10)
        EXCLUDE USING gist (vehicle_id WITH =, tstzrange(start_at, end_at, '[)') WITH &&)
        WHERE (status = 'CONFIRMED')
);
CREATE INDEX idx_appointment_dealership_start ON appointment (dealership_id, start_at) WHERE status = 'CONFIRMED';
CREATE INDEX idx_appointment_customer         ON appointment (customer_id, start_at DESC);

-- ---------- idempotency (V1, reshaped by V3: the outcome is a reference, not a copy of the response) ----------
CREATE TABLE idempotency_key (
    customer_id     BIGINT      NOT NULL REFERENCES customer(id),
    idempotency_key TEXT        NOT NULL,
    request_hash    CHAR(64)    NOT NULL,                       -- SHA-256 of the request's meaning
    status          TEXT        NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    appointment_id  UUID REFERENCES appointment(id),            -- set when the request succeeded
    failure_code    TEXT,                                       -- set when it ended in a business failure
    failure_detail  TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (customer_id, idempotency_key),
    -- exactly one outcome once finished, none while the request is still being processed
    CONSTRAINT ck_idempotency_outcome CHECK (
        (status = 'IN_PROGRESS' AND appointment_id IS NULL AND failure_code IS NULL)
     OR (status = 'COMPLETED'   AND ((appointment_id IS NOT NULL) <> (failure_code IS NOT NULL))))
);
CREATE INDEX idx_idempotency_expires ON idempotency_key (expires_at);
```

## 3. Design decisions and why

| Decision | Reason |
|---|---|
| **Exclusion constraints**, one per resource, filtered by `status = 'CONFIRMED'` | Enforces the hard invariant in the database. Cancelling an appointment (status → `CANCELLED`) removes it from the constraint, so the slot is free again with no extra code. |
| Half-open ranges `'[)'` | Back-to-back appointments are legal; matches assumption A8. |
| Separate `end_at` and `bay_release_at` | The buffer after a service blocks the **bay** but not the technician or the vehicle (A2). One column would force one rule on all three resources. |
| Composite foreign keys (bay/technician ↔ dealership) | A bug in the service cannot attach a bay from another dealership; the database refuses it. |
| FK `(technician_id, service_type_id)` → qualification | Qualification (A3) becomes a database fact rather than only a service check. |
| UUID for `appointment.id`, `BIGINT identity` elsewhere | Appointment ids are public in URLs and must not be guessable or enumerable. Reference tables are internal and benefit from small sequential keys. (UUIDv4 index fragmentation is irrelevant at this volume; UUIDv7 is the upgrade path.) |
| `status` as `TEXT` + `CHECK` instead of a PostgreSQL `ENUM` | Adding a value to an `ENUM` is awkward in migrations; a `CHECK` is simple to change. |
| `TIMESTAMPTZ` everywhere | Instants are stored in UTC; the dealership's `time_zone` is used only to interpret working hours (A5). |
| `version` column | JPA `@Version` guards concurrent status changes (for example two cancel requests). It is **not** what prevents double booking. |
| Idempotency table keyed by `(customer_id, key)` | Keys are scoped per customer, so two customers can reuse the same string. Stored `request_hash` detects a key reused with a different body. The outcome is a reference (`appointment_id`) or a failure code, enforced by a `CHECK`; no response JSON is copied (migration `V3`). |
| VIN `CHECK` | VINs are 17 characters and never contain I, O or Q. |

## 4. Conflict handling contract (database → application)

PostgreSQL reports an exclusion violation as SQLSTATE `23P01`; Spring surfaces it as `DataIntegrityViolationException`. The service reads the **constraint name** to decide:

| Constraint violated | Meaning | Service reaction |
|---|---|---|
| `ex_appointment_bay_no_overlap` | That bay was just taken | Try the next candidate pair |
| `ex_appointment_technician_no_overlap` | That technician was just taken | Try the next candidate pair |
| `ex_appointment_vehicle_no_overlap` | The vehicle is already booked then | Stop; `409` ("vehicle already has an appointment") |
| SQLSTATE `40P01` (`deadlock_detected`) raised by the insert | Two concurrent inserts each waited on the other's constraint check; PostgreSQL aborted one as the victim. **Found by the concurrency test**, see `01-system-design.md` section 4 | Treated exactly like a lost race: try the next candidate pair (a new transaction, so retrying is safe) |
| all candidates exhausted | Slot no longer free | `409` ("slot no longer available") |

## 5. Access patterns and indexes

| Query | Served by |
|---|---|
| Is bay/technician/vehicle free for an interval? | The GiST indexes created by the exclusion constraints (they also accelerate `&&` queries) |
| Availability for a dealership on a date | `idx_appointment_dealership_start` (partial, confirmed only) |
| Technician workload that day (assignment policy A14) | same index, grouped by `technician_id` |
| Appointments of a customer | `idx_appointment_customer` |
| Find vehicle by VIN | unique index on `vin` |
| Purge expired idempotency keys | `idx_idempotency_expires` |

## 6. What the database does **not** enforce (done in the service layer)

- Working hours and "fits within one day" (A6), 15-minute alignment (A7), booking window (A9).
- That the bay's type matches the service type's required bay type (A4). It could be enforced with a denormalised column, which I judged not worth the extra complexity.
- That the vehicle belongs to the requesting customer.
- That the dealership time zone is a valid IANA id.

## 7. Seed data (`V2__seed.sql`, for local runs and tests)

Two dealerships in different time zones (to exercise A5), two bay types, three service types with different durations and buffers, five bays, six technicians with overlapping qualifications, three customers with vehicles.

## 8. Open points for your review

1. `end_at` is stored (not derived) so that a later change to a service type's duration does not rewrite history. Agree?
2. Should cancelled appointments be kept (as now) or moved to an archive? I keep them for audit.
3. Do you want `bay_type` at all (A4)? Removing it simplifies the model but makes bay selection less realistic.

## 9. Entity mapping (ORM)

Each table is mapped by a JPA entity in `entity/`. `ddl-auto: validate` makes Hibernate check every mapped column against the Flyway schema at startup.

| Table | Entity | Notes |
|---|---|---|
| `dealership` + `dealership_working_hours` | `DealershipEntity` | Schedule mapped as `@ElementCollection` `Map<Short, WorkingHoursEmbeddable>` keyed by the ISO weekday; loaded with `join fetch` |
| `service_type` | `ServiceTypeEntity` | `requiredBayTypeId` kept as a plain id |
| `service_bay` | `ServiceBayEntity` | queried by id only |
| `technician` + `technician_qualification` | `TechnicianEntity` | qualifications as `@ManyToMany` |
| `vehicle` | `VehicleEntity` | `vin` is `CHAR(17)`, so it needs `@JdbcTypeCode(SqlTypes.CHAR)` for schema validation |
| `appointment` | `AppointmentEntity` | foreign keys as plain ids, `status` as a string enum, `@Version` on `version` |

Pitfalls found while mapping (each is covered by a test):

- **`TIME` columns and time zones.** With `hibernate.jdbc.time_zone=UTC`, Hibernate shifted `TIME` values by the JVM's offset. Opening hours are wall-clock times with no zone, so the setting was removed. Test JVMs run in `Pacific/Auckland` to make such bugs visible on every machine.
- **`SMALLINT` key.** `day_of_week` is `SMALLINT`, so the map key is a `Short`; mapping it to `Integer` fails schema validation.
- **Constructor projections.** `select new ...AppointmentWindow(...)` maps boxed `Long` columns onto a record with primitive `long` components without trouble.

