package com.keyloop.scheduler.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class DealershipTest {

    private static final WorkingHours EIGHT_TO_FIVE = new WorkingHours(LocalTime.of(8, 0), LocalTime.of(17, 0));
    private static final WorkingHours NINE_TO_ONE = new WorkingHours(LocalTime.of(9, 0), LocalTime.of(13, 0));
    private static final ZoneId SAIGON = ZoneId.of("Asia/Ho_Chi_Minh");

    private final Dealership dealership = new Dealership(1, "Saigon", SAIGON,
            Map.of(DayOfWeek.MONDAY, EIGHT_TO_FIVE, DayOfWeek.SATURDAY, NINE_TO_ONE));

    @Test
    void hoursOnReturnsTheHoursOfThatDatesWeekday() {
        assertThat(dealership.hoursOn(LocalDate.of(2031, 3, 3))).contains(EIGHT_TO_FIVE);   // a Monday
        assertThat(dealership.hoursOn(LocalDate.of(2031, 3, 8))).contains(NINE_TO_ONE);     // a Saturday
    }

    @Test
    void hoursOnIsEmptyWhenTheDealershipIsClosedThatWeekday() {
        assertThat(dealership.hoursOn(LocalDate.of(2031, 3, 2))).isEmpty();                 // a Sunday
    }

    @Test
    void theScheduleCannotBeChangedAfterwards() {
        assertThatThrownBy(() -> dealership.schedule().put(DayOfWeek.SUNDAY, NINE_TO_ONE))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void theRecordKeepsItsOwnCopyOfTheScheduleItWasGiven() {
        Map<DayOfWeek, WorkingHours> source = new HashMap<>(Map.of(DayOfWeek.MONDAY, EIGHT_TO_FIVE));
        Dealership copy = new Dealership(2, "Copy", SAIGON, source);

        source.put(DayOfWeek.TUESDAY, NINE_TO_ONE);

        assertThat(copy.hoursOn(LocalDate.of(2031, 3, 4))).isEmpty();                       // Tuesday was added later
    }
}
