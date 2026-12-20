package com.keyloop.scheduler.controller;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.keyloop.scheduler.dto.request.CreateAppointmentRequest;
import com.keyloop.scheduler.dto.response.ApiResponse;
import com.keyloop.scheduler.dto.response.AppointmentResponse;
import com.keyloop.scheduler.model.BookingResult;
import com.keyloop.scheduler.service.AppointmentService;
import com.keyloop.scheduler.service.BookingService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/** HTTP adapter for appointments. No business rules here; errors are thrown and translated centrally. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@RestController
@RequestMapping("/api/v1/appointments")
class AppointmentController {

    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final String REPLAYED = "Idempotent-Replayed";

    private final BookingService booking;
    private final AppointmentService appointments;

    /**
     * Books an appointment. {@code 201 Created} with a {@code Location}; when the same request is repeated with the
     * same key, the original result is returned again with {@code Idempotent-Replayed: true} and no second
     * appointment is created.
     */
    @PostMapping
    ResponseEntity<ApiResponse<AppointmentResponse>> create(
            @RequestHeader(IDEMPOTENCY_KEY) @NotBlank @Size(max = 128) String idempotencyKey,
            @Valid @RequestBody CreateAppointmentRequest request) {
        BookingResult result = booking.book(idempotencyKey, request.toCommand());
        AppointmentResponse body = AppointmentResponse.from(result.details());

        ResponseEntity.BodyBuilder response = ResponseEntity
                .created(URI.create("/api/v1/appointments/" + body.id()))
                .cacheControl(CacheControl.noStore());
        if (result.replayed()) {
            response.header(REPLAYED, "true");
        }
        return response.body(ApiResponse.ok(body));
    }

    /**
     * Reads one appointment. The {@code ETag} is its version, which changes whenever the appointment does. It is
     * always read from the database: someone who has just booked must see the record.
     */
    @GetMapping("/{id}")
    ResponseEntity<ApiResponse<AppointmentResponse>> get(@PathVariable UUID id) {
        AppointmentResponse body = AppointmentResponse.from(appointments.getDetails(id));
        return ResponseEntity.ok()
                .eTag(String.valueOf(body.version()))
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(body));
    }
}
