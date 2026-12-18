package com.keyloop.scheduler.model;

import java.time.Instant;

/**
 * What an existing confirmed appointment occupies (a read model, not the persistent entity). The bay is busy until
 * {@code bayReleaseAt} (service end plus buffer); the technician and the vehicle only until {@code endAt} (A2).
 */
public record AppointmentWindow(long bayId, long technicianId, long vehicleId,
                                Instant startAt, Instant endAt, Instant bayReleaseAt) {

    /** When the bay is unavailable to others. */
    public TimeWindow bayWindow() {
        return new TimeWindow(startAt, bayReleaseAt);
    }

    /** When the technician (and the vehicle) are unavailable to others. */
    public TimeWindow technicianWindow() {
        return new TimeWindow(startAt, endAt);
    }
}
