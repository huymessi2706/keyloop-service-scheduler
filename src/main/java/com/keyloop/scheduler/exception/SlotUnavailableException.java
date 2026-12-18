package com.keyloop.scheduler.exception;

/** No free bay and qualified technician is left for the requested start time (possibly taken by a concurrent request). */
public class SlotUnavailableException extends SchedulerException {

    public SlotUnavailableException(String message) {
        super(ErrorCode.SLOT_UNAVAILABLE, message);
    }
}
