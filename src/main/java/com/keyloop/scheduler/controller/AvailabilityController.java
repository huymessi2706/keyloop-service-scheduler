package com.keyloop.scheduler.controller;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.keyloop.scheduler.dto.request.AvailabilityRequest;
import com.keyloop.scheduler.dto.response.ApiResponse;
import com.keyloop.scheduler.dto.response.AvailabilityResponse;
import com.keyloop.scheduler.model.Availability;
import com.keyloop.scheduler.service.AvailabilityService;

import jakarta.validation.Valid;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * HTTP adapter only: bind and validate the request DTO, call the service, wrap the result. No business rules
 * here. Errors are thrown, never caught; the GlobalExceptionHandler translates them.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@RestController
@RequestMapping("/api/v1/availability")
class AvailabilityController {

    private final AvailabilityService service;

    @GetMapping
    ResponseEntity<ApiResponse<AvailabilityResponse>> getAvailability(@Valid @ModelAttribute AvailabilityRequest request) {
        Availability availability = service.getAvailability(request.dealershipId(), request.serviceTypeId(),
                request.date(), request.vehicleId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())          // the server-side cache is not the client's business
                .body(ApiResponse.ok(AvailabilityResponse.from(availability)));
    }
}
