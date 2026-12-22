-- The outcome of an idempotent request is stored as a reference, not as a copy of the response body:
-- a successful booking points at its appointment, a business failure keeps its error code and detail.
-- A replay of a success therefore always returns the appointment as it is now, and no JSON is serialised
-- inside the service layer.
ALTER TABLE idempotency_key
    DROP COLUMN response_status,
    DROP COLUMN response_body,
    ADD COLUMN failure_code   TEXT,
    ADD COLUMN failure_detail TEXT;

-- Exactly one outcome once the request is finished, none while it is still being processed.
ALTER TABLE idempotency_key
    ADD CONSTRAINT ck_idempotency_outcome CHECK (
        (status = 'IN_PROGRESS' AND appointment_id IS NULL AND failure_code IS NULL)
     OR (status = 'COMPLETED'   AND ((appointment_id IS NOT NULL) <> (failure_code IS NOT NULL))));
