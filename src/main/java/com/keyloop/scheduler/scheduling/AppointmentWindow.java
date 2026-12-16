package com.keyloop.scheduler.scheduling;

import java.time.Instant;

/**
 * What an existing confirmed appointment occupies. The bay is busy until {@code bayReleaseAt} (service end plus
 * buffer); the technician and the vehicle only until {@code endAt} (A2).
 */
public record AppointmentWindow(long bayId, long technicianId, long vehicleId,
                                Instant startAt, Instant endAt, Instant bayReleaseAt) {
}
