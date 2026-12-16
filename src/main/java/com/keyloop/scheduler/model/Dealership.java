package com.keyloop.scheduler.model;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;

/**
 * A dealership with its weekly opening schedule. "Is it open that day, and when" is a question about the
 * dealership, so it is answered here ({@link #hoursOn}); if holidays are added later only this method changes.
 */
public record Dealership(long id, String name, ZoneId timeZone, Map<DayOfWeek, WorkingHours> schedule) {

    public Dealership {
        schedule = Map.copyOf(schedule);
    }

    /** Empty when the dealership is closed on that date's weekday. */
    public Optional<WorkingHours> hoursOn(LocalDate date) {
        return Optional.ofNullable(schedule.get(date.getDayOfWeek()));
    }
}
