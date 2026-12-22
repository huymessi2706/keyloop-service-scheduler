package com.keyloop.scheduler.dto.request;

import java.time.OffsetDateTime;

import com.keyloop.scheduler.model.BookingCommand;

import io.swagger.v3.oas.annotations.media.Schema;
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
        @Schema(description = "The customer booking (treated as the caller's identity until authentication exists)", example = "1")
        @NotNull @Positive Long customerId,
        @Schema(description = "The vehicle to service; it must belong to the customer", example = "2")
        @NotNull @Positive Long vehicleId,
        @Schema(description = "The dealership", example = "1")
        @NotNull @Positive Long dealershipId,
        @Schema(description = "The service to book", example = "2")
        @NotNull @Positive Long serviceTypeId,
        @Schema(description = "When the service starts. Must include an offset, be on a 15-minute boundary of the dealership's local time, "
                + "and the whole appointment (with the bay buffer) must fit in the working hours",
                example = "2026-12-21T09:00:00+07:00")
        @NotNull OffsetDateTime startAt) {

    public BookingCommand toCommand() {
        return new BookingCommand(customerId, vehicleId, dealershipId, serviceTypeId, startAt.toInstant());
    }
}
