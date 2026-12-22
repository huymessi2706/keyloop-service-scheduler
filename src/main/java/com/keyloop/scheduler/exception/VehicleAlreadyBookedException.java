package com.keyloop.scheduler.exception;

/** The vehicle already has a confirmed appointment overlapping the requested time. */
public class VehicleAlreadyBookedException extends SchedulerException {

    public VehicleAlreadyBookedException(String message) {
        super(ErrorCode.VEHICLE_ALREADY_BOOKED, message);
    }
}
