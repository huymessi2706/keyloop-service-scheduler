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

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/** HTTP adapter for appointments. No business rules here; errors are thrown and translated centrally. */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@RestController
@RequestMapping("/api/v1/appointments")
@Tag(name = "Appointments", description = "Book and read service appointments")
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
    @Operation(operationId = "bookAppointment", summary = "Book an appointment",
            description = "Assigns a service bay and a qualified technician (the one with the least work that day) and stores the "
                    + "appointment. PostgreSQL guarantees that a bay, a technician or a vehicle is never booked twice for overlapping "
                    + "times, however many requests arrive at once. Repeating a request with the same Idempotency-Key returns the "
                    + "same appointment instead of booking again.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Booked",
            headers = {@Header(name = "Location", description = "Where to read the appointment"),
                    @Header(name = "Idempotent-Replayed", description = "true when this is the answer to an earlier identical request")})
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
            description = "Missing Idempotency-Key, malformed JSON (for example a start time without an offset) or invalid fields",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "The vehicle belongs to another customer",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Unknown customer, vehicle, dealership or service type",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
            description = "No bay or qualified technician is left (SLOT_UNAVAILABLE), the vehicle is already booked then "
                    + "(VEHICLE_ALREADY_BOOKED), or the same key is still being processed (REQUEST_IN_PROGRESS)",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "422",
            description = "A booking rule is broken (past, closed day, not on a 15-minute boundary, outside working hours, "
                    + "beyond 90 days), the dealership cannot perform the service, or the key was used for a different request",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @PostMapping
    ResponseEntity<ApiResponse<AppointmentResponse>> create(
            @Parameter(description = "Identifies this booking so a retry is safe. Use a new value (for example a UUID) for each new booking "
                    + "and the same value when retrying", example = "3f1b8f0e-9a53-4a52-9f3f-5d9d6f1c2b11")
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
    @Operation(operationId = "getAppointment", summary = "Read an appointment",
            description = "Returns the appointment whatever its status. The ETag header is the appointment's version.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "The appointment",
            headers = @Header(name = "ETag", description = "The appointment's version"))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "The id is not a UUID",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "No such appointment",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
    @GetMapping("/{id}")
    ResponseEntity<ApiResponse<AppointmentResponse>> get(
            @Parameter(description = "The appointment id returned when it was booked", example = "8febd26d-6bbd-4561-96ea-f200a1a1a627")
            @PathVariable UUID id) {
        AppointmentResponse body = AppointmentResponse.from(appointments.getDetails(id));
        return ResponseEntity.ok()
                .eTag(String.valueOf(body.version()))
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(body));
    }
}
