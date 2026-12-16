package com.keyloop.scheduler.controller;

import java.time.LocalDate;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.constraints.Positive;
import com.keyloop.scheduler.dto.response.AvailabilityResponse;
import com.keyloop.scheduler.model.Availability;
import com.keyloop.scheduler.service.AvailabilityService;

/**
 * HTTP adapter only: parse and validate input, call the service, shape the output. No business rules here.
 * Errors are thrown, never caught; the GlobalExceptionHandler translates them.
 */
@RestController
@RequestMapping("/api/v1/availability")
class AvailabilityController {

    private final AvailabilityService service;

    AvailabilityController(AvailabilityService service) {
        this.service = service;
    }

    @GetMapping
    ResponseEntity<AvailabilityResponse> getAvailability(
            @RequestParam @Positive Long dealershipId,
            @RequestParam @Positive Long serviceTypeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) @Positive Long vehicleId) {
        Availability availability = service.getAvailability(dealershipId, serviceTypeId, date, vehicleId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())          // the server-side cache is not the client's business
                .body(AvailabilityResponse.from(availability));
    }
}
