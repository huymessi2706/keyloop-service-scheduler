package com.keyloop.scheduler.common.error;

/** The request is well-formed but breaks a business rule (past date, beyond the booking window, ...). */
public class InvalidBookingRequestException extends SchedulerException {

    public InvalidBookingRequestException(String message) {
        super(ErrorCode.INVALID_BOOKING_REQUEST, message);
    }
}
