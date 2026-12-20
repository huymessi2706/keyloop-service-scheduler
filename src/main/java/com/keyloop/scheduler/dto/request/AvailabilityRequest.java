package com.keyloop.scheduler.dto.request;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * Query parameters of {@code GET /api/v1/availability}, bound and validated as one object so that
 * <em>all</em> problems are reported together, not just the first one.
 *
 * @param date       the dealership-local date, {@code yyyy-MM-dd}
 * @param vehicleId  optional; when given, starts where this vehicle is already booked are left out
 */
public record AvailabilityRequest(
        @Schema(description = "The dealership", example = "1")
        @NotNull @Positive Long dealershipId,
        @Schema(description = "The service to book (it fixes the duration, the bay buffer and the bay type)", example = "2")
        @NotNull @Positive Long serviceTypeId,
        @Schema(description = "The day, as a date in the dealership's own time zone", example = "2026-12-21")
        @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
        @Schema(description = "Optional. When given, start times where this vehicle already has an appointment are left out",
                example = "25")
        @Positive Long vehicleId) {
}
