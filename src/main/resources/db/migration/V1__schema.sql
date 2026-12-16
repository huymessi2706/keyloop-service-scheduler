-- Schema for the Service Scheduler. Design rationale: docs/03-database-design.md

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
    code  TEXT NOT NULL UNIQUE,
    name  TEXT NOT NULL
);

CREATE TABLE service_type (
    id                   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code                 TEXT   NOT NULL UNIQUE,
    name                 TEXT   NOT NULL,
    duration_minutes     INT    NOT NULL CHECK (duration_minutes > 0),
    buffer_minutes       INT    NOT NULL DEFAULT 0 CHECK (buffer_minutes >= 0),   -- extends the bay only (A2)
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
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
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
    version         BIGINT      NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT ck_appointment_interval CHECK (end_at > start_at AND bay_release_at >= end_at),

    CONSTRAINT fk_appointment_bay_dealership
        FOREIGN KEY (service_bay_id, dealership_id) REFERENCES service_bay (id, dealership_id),
    CONSTRAINT fk_appointment_tech_dealership
        FOREIGN KEY (technician_id, dealership_id) REFERENCES technician (id, dealership_id),
    CONSTRAINT fk_appointment_tech_qualified
        FOREIGN KEY (technician_id, service_type_id) REFERENCES technician_qualification (technician_id, service_type_id),

    -- THE invariants: no overlapping CONFIRMED intervals per resource (half-open ranges, A8)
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

-- ---------- idempotency ----------
CREATE TABLE idempotency_key (
    customer_id     BIGINT      NOT NULL REFERENCES customer(id),
    idempotency_key TEXT        NOT NULL,
    request_hash    CHAR(64)    NOT NULL,
    status          TEXT        NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    response_status INT,
    response_body   JSONB,
    appointment_id  UUID REFERENCES appointment(id),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (customer_id, idempotency_key)
);
CREATE INDEX idx_idempotency_expires ON idempotency_key (expires_at);
