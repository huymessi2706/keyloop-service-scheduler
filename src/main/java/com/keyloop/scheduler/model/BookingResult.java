package com.keyloop.scheduler.model;

/** The outcome of a booking request; {@code replayed} is true when it is the answer to an earlier identical request. */
public record BookingResult(AppointmentDetails details, boolean replayed) {
}
