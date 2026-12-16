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

/**
 * A booked appointment. Associations are kept as plain ids on purpose: the database enforces the integrity
 * (composite foreign keys and exclusion constraints, see docs/03), and the booking flow never needs the related
 * rows loaded. Read-only for now; creation arrives with POST /appointments.
 */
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
    @Column(nullable = false)
    private long version;

    protected AppointmentEntity() {
    }

    public UUID getId() {
        return id;
    }

    public Long getCustomerId() {
        return customerId;
    }

    public Long getVehicleId() {
        return vehicleId;
    }

    public Long getDealershipId() {
        return dealershipId;
    }

    public Long getServiceTypeId() {
        return serviceTypeId;
    }

    public Long getServiceBayId() {
        return serviceBayId;
    }

    public Long getTechnicianId() {
        return technicianId;
    }

    public Instant getStartAt() {
        return startAt;
    }

    public Instant getEndAt() {
        return endAt;
    }

    public Instant getBayReleaseAt() {
        return bayReleaseAt;
    }

    public AppointmentStatus getStatus() {
        return status;
    }

    public long getVersion() {
        return version;
    }
}
