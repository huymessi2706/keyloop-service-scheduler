package com.keyloop.scheduler.exception;

/**
 * The stored business failure of an earlier request with the same idempotency key, thrown again so the client
 * receives the same answer on a retry.
 */
public class ReplayedFailureException extends SchedulerException {

    public ReplayedFailureException(ErrorCode code, String detail) {
        super(code, detail);
    }
}
