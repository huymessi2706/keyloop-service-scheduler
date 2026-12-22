package com.keyloop.scheduler.exception;

/** The vehicle belongs to someone else than the customer who tries to book it. */
public class VehicleNotOwnedException extends SchedulerException {

    public VehicleNotOwnedException(long vehicleId, long customerId) {
        super(ErrorCode.VEHICLE_NOT_OWNED, "Vehicle " + vehicleId + " does not belong to customer " + customerId);
    }
}
