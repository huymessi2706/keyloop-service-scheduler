package com.keyloop.scheduler.common.error;

/**
 * Base of all business exceptions. Deliberately <b>unchecked</b>: Spring's {@code @Transactional} rolls back on
 * unchecked exceptions by default, and callers are not forced to handle what only the
 * {@code GlobalExceptionHandler} should translate into an HTTP response.
 */
public abstract class SchedulerException extends RuntimeException {

    private final ErrorCode errorCode;

    protected SchedulerException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
