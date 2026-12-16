package com.keyloop.scheduler.common.error;

import java.net.URI;
import java.util.Locale;

import org.springframework.http.HttpStatus;

/**
 * Stable, machine-readable error codes. The mapping to HTTP status is documented in
 * docs/01-system-design.md section 5b. Clients should switch on {@link #name()}, not on the message.
 */
public enum ErrorCode {

    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Validation failed"),
    INVALID_PARAMETER(HttpStatus.BAD_REQUEST, "Invalid parameter"),
    MALFORMED_REQUEST(HttpStatus.BAD_REQUEST, "Malformed request"),
    MISSING_HEADER(HttpStatus.BAD_REQUEST, "Missing header"),

    VEHICLE_NOT_OWNED(HttpStatus.FORBIDDEN, "Vehicle not owned by customer"),

    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "Resource not found"),

    SLOT_UNAVAILABLE(HttpStatus.CONFLICT, "Slot no longer available"),
    VEHICLE_ALREADY_BOOKED(HttpStatus.CONFLICT, "Vehicle already booked"),
    REQUEST_IN_PROGRESS(HttpStatus.CONFLICT, "Request in progress"),
    APPOINTMENT_STATE_INVALID(HttpStatus.CONFLICT, "Appointment cannot be changed in its current state"),
    CONCURRENT_MODIFICATION(HttpStatus.CONFLICT, "Concurrent modification"),

    INVALID_BOOKING_REQUEST(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid booking request"),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_ENTITY, "Idempotency key reused with a different request"),
    SERVICE_NOT_AVAILABLE_AT_DEALERSHIP(HttpStatus.UNPROCESSABLE_ENTITY, "Service not available at this dealership"),

    /** Framework-level HTTP errors that have no business meaning (404 for unknown URL, 405, 415, ...). */
    HTTP_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "HTTP error"),
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Service temporarily unavailable"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");

    private final HttpStatus status;
    private final String title;

    ErrorCode(HttpStatus status, String title) {
        this.status = status;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }

    /** Problem type, e.g. {@code urn:keyloop:scheduler:problem:slot-unavailable}. */
    public URI type() {
        return URI.create("urn:keyloop:scheduler:problem:" + name().toLowerCase(Locale.ROOT).replace('_', '-'));
    }
}
