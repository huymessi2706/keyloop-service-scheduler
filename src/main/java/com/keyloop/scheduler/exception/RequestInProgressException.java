package com.keyloop.scheduler.exception;

/** The same idempotency key is still being processed by another request. */
public class RequestInProgressException extends SchedulerException {

    public RequestInProgressException(String message) {
        super(ErrorCode.REQUEST_IN_PROGRESS, message);
    }
}
