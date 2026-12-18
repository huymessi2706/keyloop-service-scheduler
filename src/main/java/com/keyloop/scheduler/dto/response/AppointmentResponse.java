package com.keyloop.scheduler.dto.response;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;

import com.keyloop.scheduler.model.AppointmentDetails;
import com.keyloop.scheduler.model.AppointmentStatus;

/** The {@code data} of an appointment (docs/04-api-design.md section 4). Times are in the dealership's zone. */
public record AppointmentResponse(
        UUID id, AppointmentStatus status,
        CustomerRef customer, VehicleRef vehicle, DealershipRef dealership, ServiceTypeRef serviceType,
        BayRef serviceBay, TechnicianRef technician,
        OffsetDateTime startAt, OffsetDateTime endAt, Instant createdAt, long version) {

    public record CustomerRef(long id, String fullName) {
    }

    public record VehicleRef(long id, String vin, String make, String model) {
    }

    public record DealershipRef(long id, String name, String timeZone) {
    }

    public record ServiceTypeRef(long id, String code, String name, int durationMinutes) {
    }

    public record BayRef(long id, String name) {
    }

    public record TechnicianRef(long id, String fullName) {
    }

    public static AppointmentResponse from(AppointmentDetails d) {
        ZoneId zone = ZoneId.of(d.dealershipTimeZone());
        return new AppointmentResponse(d.id(), d.status(),
                new CustomerRef(d.customerId(), d.customerName()),
                new VehicleRef(d.vehicleId(), d.vin(), d.make(), d.model()),
                new DealershipRef(d.dealershipId(), d.dealershipName(), d.dealershipTimeZone()),
                new ServiceTypeRef(d.serviceTypeId(), d.serviceTypeCode(), d.serviceTypeName(), d.durationMinutes()),
                new BayRef(d.serviceBayId(), d.serviceBayName()),
                new TechnicianRef(d.technicianId(), d.technicianName()),
                d.startAt().atZone(zone).toOffsetDateTime(), d.endAt().atZone(zone).toOffsetDateTime(),
                d.createdAt(), d.version());
    }
}
