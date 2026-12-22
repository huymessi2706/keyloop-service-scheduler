package com.keyloop.scheduler.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import com.keyloop.scheduler.exception.InvalidBookingRequestException;
import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.model.WorkingHours;

/**
 * The rules a requested start time must satisfy, as pure functions (no Spring, no database). Every violation is an
 * {@link InvalidBookingRequestException} with a message that says exactly which rule was broken.
 */
public final class BookingRules {

    private BookingRules() {
    }

    /** When and for how long a validated appointment occupies things. */
    public record Timing(Instant start, Instant end, Instant bayRelease, LocalDate date, WorkingHours hours,
                         ZoneId zone) {

        /** The start as the dealership's own clock shows it, for messages a person will read. */
        public OffsetDateTime startLocal() {
            return start.atZone(zone).toOffsetDateTime();
        }

        public Instant openAt() {
            return date.atTime(hours.open()).atZone(zone).toInstant();
        }

        public Instant closeAt() {
            return date.atTime(hours.close()).atZone(zone).toInstant();
        }
    }

    /** "Today" must be the dealership's local date, which is why the caller passes it in (A5, A9). */
    public static void requireDateInWindow(LocalDate date, LocalDate today, int maxDaysAhead) {
        if (date.isBefore(today)) {
            throw new InvalidBookingRequestException("The date " + date + " is in the past");
        }
        if (date.isAfter(today.plusDays(maxDaysAhead))) {
            throw new InvalidBookingRequestException("The date " + date + " is more than " + maxDaysAhead
                    + " days ahead");
        }
    }

    public static Timing validate(Instant startAt, Dealership dealership, ServiceType serviceType, Instant now,
                                  int granularityMinutes, int maxDaysAhead) {
        ZoneId zone = dealership.timeZone();
        ZonedDateTime local = startAt.atZone(zone);
        LocalDate date = local.toLocalDate();

        requireDateInWindow(date, LocalDate.ofInstant(now, zone), maxDaysAhead);
        if (!startAt.isAfter(now)) {
            throw new InvalidBookingRequestException("The start time " + local.toLocalDateTime()
                    + " (dealership local time) is in the past");
        }
        WorkingHours hours = dealership.hoursOn(date).orElseThrow(() -> new InvalidBookingRequestException(
                "The dealership is closed on " + date.getDayOfWeek() + " " + date));

        LocalTime time = local.toLocalTime();
        boolean aligned = time.getSecond() == 0 && time.getNano() == 0
                && (time.getHour() * 60 + time.getMinute()) % granularityMinutes == 0;
        if (!aligned) {
            throw new InvalidBookingRequestException("The start time must be on a " + granularityMinutes
                    + "-minute boundary of the dealership's local time, but was " + time);
        }

        Instant end = startAt.plusSeconds(serviceType.durationMinutes() * 60L);
        Instant bayRelease = end.plusSeconds(serviceType.bufferMinutes() * 60L);
        Timing timing = new Timing(startAt, end, bayRelease, date, hours, zone);
        if (startAt.isBefore(timing.openAt()) || bayRelease.isAfter(timing.closeAt())) {
            throw new InvalidBookingRequestException("The appointment, including its "
                    + serviceType.bufferMinutes() + "-minute bay buffer, must fall within the working hours "
                    + hours.open() + "-" + hours.close());
        }
        return timing;
    }
}
