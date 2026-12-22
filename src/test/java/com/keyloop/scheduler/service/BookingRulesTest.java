package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.keyloop.scheduler.exception.InvalidBookingRequestException;
import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.model.WorkingHours;

/** Every reason a requested start time can be refused, each with the message that says which rule was broken. */
class BookingRulesTest {

    private static final ZoneId SAIGON = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final WorkingHours EIGHT_TO_FIVE = new WorkingHours(LocalTime.of(8, 0), LocalTime.of(17, 0));
    /** Open Monday to Saturday, closed Sunday. */
    private static final Dealership DEALERSHIP = new Dealership(1, "Saigon", SAIGON, Map.of(
            DayOfWeek.MONDAY, EIGHT_TO_FIVE, DayOfWeek.TUESDAY, EIGHT_TO_FIVE, DayOfWeek.WEDNESDAY, EIGHT_TO_FIVE,
            DayOfWeek.THURSDAY, EIGHT_TO_FIVE, DayOfWeek.FRIDAY, EIGHT_TO_FIVE, DayOfWeek.SATURDAY, EIGHT_TO_FIVE));
    private static final ServiceType FULL_SERVICE = new ServiceType(2, "FULL_SERVICE", "Full service", 90, 15, 7);
    private static final ServiceType OIL_CHANGE = new ServiceType(1, "OIL_CHANGE", "Oil change", 45, 0, 7);

    private static final Instant NOW = Instant.parse("2031-03-01T00:00:00Z");              // Saturday 07:00 in Saigon

    private static Instant local(String isoLocalDateTime) {
        return LocalDate.parse(isoLocalDateTime.substring(0, 10))
                .atTime(LocalTime.parse(isoLocalDateTime.substring(11))).atZone(SAIGON).toInstant();
    }

    private static BookingRules.Timing validate(String start, ServiceType service) {
        return BookingRules.validate(local(start), DEALERSHIP, service, NOW, 15, 90);
    }

    @Test
    void aValidStartYieldsTheEndAndTheBayReleaseTime() {
        BookingRules.Timing timing = validate("2031-03-03T09:00", FULL_SERVICE);

        assertThat(timing.start()).isEqualTo(local("2031-03-03T09:00"));
        assertThat(timing.end()).isEqualTo(local("2031-03-03T10:30"));            // 90 minutes of work
        assertThat(timing.bayRelease()).isEqualTo(local("2031-03-03T10:45"));     // plus a 15 minute buffer
        assertThat(timing.date()).isEqualTo(LocalDate.of(2031, 3, 3));
        assertThat(timing.openAt()).isEqualTo(local("2031-03-03T08:00"));
        assertThat(timing.closeAt()).isEqualTo(local("2031-03-03T17:00"));
    }

    @Test
    void theFirstAndTheLastStartThatFitAreBothAccepted() {
        assertThatCode(() -> validate("2031-03-03T08:00", FULL_SERVICE)).doesNotThrowAnyException();
        // 15:15 + 90 + 15 minutes = exactly 17:00, closing time
        assertThatCode(() -> validate("2031-03-03T15:15", FULL_SERVICE)).doesNotThrowAnyException();
    }

    @Test
    void aStartBeforeOpeningIsRefused() {
        assertThatThrownBy(() -> validate("2031-03-03T07:45", FULL_SERVICE))
                .isInstanceOf(InvalidBookingRequestException.class)
                .hasMessageContaining("working hours 08:00-17:00");
    }

    @Test
    void aStartWhoseBufferWouldOverrunClosingTimeIsRefusedEvenThoughTheWorkWouldFit() {
        assertThatThrownBy(() -> validate("2031-03-03T15:30", FULL_SERVICE))        // work ends 17:00, bay held to 17:15
                .isInstanceOf(InvalidBookingRequestException.class)
                .hasMessageContaining("15-minute bay buffer");
    }

    @Test
    void aServiceWithoutBufferMayEndExactlyAtClosingTime() {
        assertThatCode(() -> validate("2031-03-03T16:15", OIL_CHANGE)).doesNotThrowAnyException();
        assertThatThrownBy(() -> validate("2031-03-03T16:30", OIL_CHANGE))
                .isInstanceOf(InvalidBookingRequestException.class);
    }

    @Test
    void aClosedWeekdayIsRefusedAndNamesTheDay() {
        assertThatThrownBy(() -> validate("2031-03-02T09:00", FULL_SERVICE))        // a Sunday
                .isInstanceOf(InvalidBookingRequestException.class)
                .hasMessageContaining("closed on SUNDAY");
    }

    @Test
    void aStartThatIsNotOnAGranularityBoundaryIsRefused() {
        assertThatThrownBy(() -> validate("2031-03-03T09:10", FULL_SERVICE))
                .isInstanceOf(InvalidBookingRequestException.class)
                .hasMessageContaining("15-minute boundary");
    }

    @Test
    void aStartWithSecondsIsNotOnABoundary() {
        Instant withSeconds = local("2031-03-03T09:00").plusSeconds(30);

        assertThatThrownBy(() -> BookingRules.validate(withSeconds, DEALERSHIP, FULL_SERVICE, NOW, 15, 90))
                .isInstanceOf(InvalidBookingRequestException.class)
                .hasMessageContaining("boundary");
    }

    @Test
    void alignmentIsJudgedInTheDealershipsLocalTimeNotInUtc() {
        ZoneId kolkata = ZoneId.of("Asia/Kolkata");                                  // UTC+05:30
        Dealership mumbai = new Dealership(2, "Mumbai", kolkata, Map.of(DayOfWeek.TUESDAY,
                new WorkingHours(LocalTime.of(9, 0), LocalTime.of(18, 0))));
        Instant nineLocal = LocalDate.of(2031, 3, 4).atTime(9, 0).atZone(kolkata).toInstant();   // 03:30 UTC

        assertThatCode(() -> BookingRules.validate(nineLocal, mumbai, FULL_SERVICE, NOW, 15, 90))
                .doesNotThrowAnyException();
    }

    @Test
    void aDatePastIsRefusedUsingTheDealershipsToday() {
        assertThatThrownBy(() -> validate("2031-02-28T09:00", FULL_SERVICE))
                .isInstanceOf(InvalidBookingRequestException.class)
                .hasMessageContaining("2031-02-28 is in the past");
    }

    @Test
    void aStartEarlierTodayIsInThePastEvenThoughTheDateIsFine() {
        Instant tenLocal = local("2031-03-03T10:00");

        assertThatThrownBy(() -> BookingRules.validate(local("2031-03-03T09:00"), DEALERSHIP, FULL_SERVICE,
                tenLocal, 15, 90))
                .isInstanceOf(InvalidBookingRequestException.class)
                .hasMessageContaining("is in the past");
    }

    @Test
    void aStartExactlyNowIsInThePast() {
        Instant start = local("2031-03-03T09:00");

        assertThatThrownBy(() -> BookingRules.validate(start, DEALERSHIP, FULL_SERVICE, start, 15, 90))
                .isInstanceOf(InvalidBookingRequestException.class);
    }

    @Test
    void theBookingWindowIncludesTheLastAllowedDayButNotTheNext() {
        LocalDate today = LocalDate.of(2031, 3, 1);

        assertThatCode(() -> BookingRules.requireDateInWindow(today.plusDays(90), today, 90)).doesNotThrowAnyException();
        assertThatThrownBy(() -> BookingRules.requireDateInWindow(today.plusDays(91), today, 90))
                .isInstanceOf(InvalidBookingRequestException.class).hasMessageContaining("90 days ahead");
        assertThatCode(() -> BookingRules.requireDateInWindow(today, today, 90)).doesNotThrowAnyException();
    }

    @Test
    void theStartIsShownInTheDealershipsOwnTimeForMessages() {
        BookingRules.Timing timing = validate("2031-03-03T09:00", FULL_SERVICE);

        assertThat(timing.startLocal().toString()).isEqualTo("2031-03-03T09:00+07:00");
    }
}
