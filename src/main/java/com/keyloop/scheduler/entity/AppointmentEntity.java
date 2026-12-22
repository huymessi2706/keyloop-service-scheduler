package com.keyloop.scheduler.entity;

import java.time.Instant;
import java.util.UUID;

import com.keyloop.scheduler.model.AppointmentStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A booked appointment. Associations are kept as plain ids on purpose: the database enforces the integrity
 * (composite foreign keys and exclusion constraints, see docs/03), and the booking flow never needs the related
 * rows loaded.
 */
@Data
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "appointment")
public class AppointmentEntity {

    @Id
    private UUID id;

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "vehicle_id", nullable = false)
    private Long vehicleId;

    @Column(name = "dealership_id", nullable = false)
    private Long dealershipId;

    @Column(name = "service_type_id", nullable = false)
    private Long serviceTypeId;

    @Column(name = "service_bay_id", nullable = false)
    private Long serviceBayId;

    @Column(name = "technician_id", nullable = false)
    private Long technicianId;

    @Column(name = "start_at", nullable = false)
    private Instant startAt;

    @Column(name = "end_at", nullable = false)
    private Instant endAt;

    @Column(name = "bay_release_at", nullable = false)
    private Instant bayReleaseAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AppointmentStatus status;

    /** Optimistic lock for status changes (two concurrent cancels). It is not what prevents double booking. */
    @Version
    private Long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** A new confirmed appointment. The version is left null so that Spring Data persists instead of merging. */
    public static AppointmentEntity confirmed(UUID id, long customerId, long vehicleId, long dealershipId,
                                              long serviceTypeId, long serviceBayId, long technicianId,
                                              Instant startAt, Instant endAt, Instant bayReleaseAt, Instant now) {
        AppointmentEntity entity = new AppointmentEntity();
        entity.id = id;
        entity.customerId = customerId;
        entity.vehicleId = vehicleId;
        entity.dealershipId = dealershipId;
        entity.serviceTypeId = serviceTypeId;
        entity.serviceBayId = serviceBayId;
        entity.technicianId = technicianId;
        entity.startAt = startAt;
        entity.endAt = endAt;
        entity.bayReleaseAt = bayReleaseAt;
        entity.status = AppointmentStatus.CONFIRMED;
        entity.createdAt = now;
        entity.updatedAt = now;
        return entity;
    }
}
