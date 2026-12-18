package com.keyloop.scheduler.dto.request;

import java.time.OffsetDateTime;

import com.keyloop.scheduler.model.BookingCommand;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * JSON body of {@code POST /api/v1/appointments}. The bay and the technician are not chosen by the caller; the
 * system assigns them (assumption A1).
 *
 * @param startAt must carry an offset (for example {@code 2031-03-03T09:00:00+07:00}); a value without one is
 *                rejected as malformed because "9 o'clock" means nothing without a time zone
 */
public record CreateAppointmentRequest(
        @NotNull @Positive Long customerId,
        @NotNull @Positive Long vehicleId,
        @NotNull @Positive Long dealershipId,
        @NotNull @Positive Long serviceTypeId,
        @NotNull OffsetDateTime startAt) {

    public BookingCommand toCommand() {
        return new BookingCommand(customerId, vehicleId, dealershipId, serviceTypeId, startAt.toInstant());
    }
}
