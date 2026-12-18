package com.keyloop.scheduler.exception;

/** The idempotency key was already used for a different request. */
public class IdempotencyKeyReusedException extends SchedulerException {

    public IdempotencyKeyReusedException(String message) {
        super(ErrorCode.IDEMPOTENCY_KEY_REUSED, message);
    }
}
