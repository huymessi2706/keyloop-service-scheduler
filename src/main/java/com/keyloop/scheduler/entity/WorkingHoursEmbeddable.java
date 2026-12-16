package com.keyloop.scheduler.entity;

import java.time.LocalTime;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

/** One weekday's opening hours, stored in {@code dealership_working_hours} and owned by the dealership. */
@Embeddable
public class WorkingHoursEmbeddable {

    @Column(name = "open_time", nullable = false)
    private LocalTime openTime;

    @Column(name = "close_time", nullable = false)
    private LocalTime closeTime;

    protected WorkingHoursEmbeddable() {
    }

    public LocalTime getOpenTime() {
        return openTime;
    }

    public LocalTime getCloseTime() {
        return closeTime;
    }
}
