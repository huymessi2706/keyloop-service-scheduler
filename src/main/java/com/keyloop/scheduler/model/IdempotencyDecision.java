package com.keyloop.scheduler.model;

import java.util.UUID;

import com.keyloop.scheduler.exception.ErrorCode;

/** What the idempotency check decided about a request. */
public sealed interface IdempotencyDecision {

    /** First time this key is seen (or its previous record had expired): process the request. */
    record Proceed() implements IdempotencyDecision {
    }

    /** The same request already succeeded: return that appointment again. */
    record ReplaySuccess(UUID appointmentId) implements IdempotencyDecision {
    }

    /** The same request already ended in a business failure: answer with the same failure again. */
    record ReplayFailure(ErrorCode code, String detail) implements IdempotencyDecision {
    }
}
