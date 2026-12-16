package com.keyloop.scheduler.model;

/** Only {@code CONFIRMED} appointments occupy a bay, a technician and a vehicle. */
public enum AppointmentStatus {
    CONFIRMED,
    CANCELLED
}
