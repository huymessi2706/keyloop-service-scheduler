package com.keyloop.scheduler.common.error;

/** A referenced entity (dealership, service type, vehicle, appointment, ...) does not exist. */
public class ResourceNotFoundException extends SchedulerException {

    public ResourceNotFoundException(String resource, Object id) {
        super(ErrorCode.RESOURCE_NOT_FOUND, resource + " " + id + " was not found");
    }
}
