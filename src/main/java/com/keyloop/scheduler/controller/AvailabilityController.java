package com.keyloop.scheduler.controller;

import org.springdoc.core.annotations.ParameterObject;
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

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "Availability", description = "Which start times a service can be booked at")
class AvailabilityController {

    private final AvailabilityService service;

    @Operation(operationId = "getAvailability", summary = "List the bookable start times",
            description = "A start time is listed when a bay of the right type and a qualified technician are free for the whole "
                    + "appointment, the bay buffer fits before closing time, and (with vehicleId) the vehicle is free. "
                    + "The answer is advisory: booking checks again, because someone else may take the slot in between.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "The bookable start times; the list is empty when nothing is free or the dealership is closed that day")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "A parameter is missing or malformed",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Unknown dealership, service type or vehicle",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "422",
            description = "The date is in the past or more than 90 days ahead, or the dealership can never perform this service",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @GetMapping
    ResponseEntity<ApiResponse<AvailabilityResponse>> getAvailability(@ParameterObject @Valid @ModelAttribute AvailabilityRequest request) {
        Availability availability = service.getAvailability(request.dealershipId(), request.serviceTypeId(),
                request.date(), request.vehicleId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())          // the server-side cache is not the client's business
                .body(ApiResponse.ok(AvailabilityResponse.from(availability)));
    }
}
