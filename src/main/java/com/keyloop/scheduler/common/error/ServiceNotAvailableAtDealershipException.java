package com.keyloop.scheduler.common.error;

/**
 * The dealership can never perform this service: it has no active bay of the required type, or no active
 * technician qualified for it. Different from "fully booked", which is just an empty slot list.
 */
public class ServiceNotAvailableAtDealershipException extends SchedulerException {

    public ServiceNotAvailableAtDealershipException(String message) {
        super(ErrorCode.SERVICE_NOT_AVAILABLE_AT_DEALERSHIP, message);
    }
}
