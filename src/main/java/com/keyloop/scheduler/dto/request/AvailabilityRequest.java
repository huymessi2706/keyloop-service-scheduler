package com.keyloop.scheduler.dto.request;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;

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
        @NotNull @Positive Long dealershipId,
        @NotNull @Positive Long serviceTypeId,
        @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
        @Positive Long vehicleId) {
}
