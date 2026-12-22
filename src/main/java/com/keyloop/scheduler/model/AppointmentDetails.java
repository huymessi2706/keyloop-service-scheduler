package com.keyloop.scheduler.model;

import java.time.Instant;
import java.util.UUID;

/**
 * An appointment together with the names behind its ids, read in one query. It is what the API shows; the
 * persistent form is {@code AppointmentEntity}.
 */
public record AppointmentDetails(
        UUID id, AppointmentStatus status, long version,
        long customerId, String customerName,
        long vehicleId, String vin, String make, String model,
        long dealershipId, String dealershipName, String dealershipTimeZone,
        long serviceTypeId, String serviceTypeCode, String serviceTypeName, int durationMinutes,
        long serviceBayId, String serviceBayName,
        long technicianId, String technicianName,
        Instant startAt, Instant endAt, Instant createdAt) {
}
