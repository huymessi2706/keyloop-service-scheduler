package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.keyloop.scheduler.model.WorkingHours;
import com.keyloop.scheduler.model.AppointmentWindow;
import com.keyloop.scheduler.model.TimeWindow;
import com.keyloop.scheduler.model.Slot;

/** The availability rule, tested as a pure function. A Monday at a dealership 7 hours ahead of UTC. */
class SlotCalculatorTest {

    private static final ZoneId SAIGON = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final LocalDate MONDAY = LocalDate.of(2031, 3, 3);
    private static final Instant LONG_BEFORE = Instant.parse("2031-03-01T00:00:00Z");
    private static final WorkingHours EIGHT_TO_FIVE = new WorkingHours(LocalTime.of(8, 0), LocalTime.of(17, 0));

    private static final List<Long> THREE_BAYS = List.of(1L, 2L, 3L);
    private static final List<Long> THREE_TECHS = List.of(10L, 11L, 12L);
    private static final long BAY_NOT_IN_PLAY = 99L;
    private static final long TECH_NOT_IN_PLAY = 98L;

    // FULL_SERVICE: 90 minutes of work, 15 minutes of bay buffer
    private static final int WORK = 90;
    private static final int BUFFER = 15;

    private static Instant at(int hour, int minute) {
        return MONDAY.atTime(hour, minute).atZone(SAIGON).toInstant();
    }

    private static SlotCalculator.Input input(List<Long> bays, List<Long> techs, List<AppointmentWindow> busy) {
        return new SlotCalculator.Input(MONDAY, SAIGON, EIGHT_TO_FIVE, WORK, BUFFER, 15, bays, techs, busy,
                List.of(), LONG_BEFORE);
    }

    private static List<Instant> starts(List<Slot> slots) {
        return slots.stream().map(Slot::start).toList();
    }

    /** A confirmed appointment from {@code hour:minute}, 90 minutes of work plus 15 minutes of bay buffer. */
    private static AppointmentWindow booked(long bay, long tech, int hour, int minute) {
        Instant start = at(hour, minute);
        return new AppointmentWindow(bay, tech, 500 + bay, start, start.plusSeconds(WORK * 60L),
                start.plusSeconds((WORK + BUFFER) * 60L));
    }

    @Test
    void emptyDayOffersEveryAlignedStartThatFitsIncludingTheBuffer() {
        List<Slot> slots = SlotCalculator.calculate(input(THREE_BAYS, THREE_TECHS, List.of()));

        // 08:00 ... 15:15: a 15:15 start ends 16:45 and releases the bay at 17:00, exactly closing time
        assertThat(slots).hasSize(30);
        assertThat(slots.get(0).start()).isEqualTo(at(8, 0));
        assertThat(slots.get(29).start()).isEqualTo(at(15, 15));
    }

    @Test
    void slotEndExcludesTheBufferBecauseTheCustomerOnlyCaresWhenTheWorkIsDone() {
        Slot first = SlotCalculator.calculate(input(THREE_BAYS, THREE_TECHS, List.of())).get(0);

        assertThat(first.end()).isEqualTo(at(9, 30));
    }

    @Test
    void aStartWhoseBufferWouldOverrunClosingTimeIsNotOffered() {
        List<Instant> starts = starts(SlotCalculator.calculate(input(THREE_BAYS, THREE_TECHS, List.of())));

        assertThat(starts).doesNotContain(at(15, 30));    // work ends 17:00 but the bay is held until 17:15
    }

    @Test
    void aServiceWithoutBufferMayEndExactlyAtClosingTime() {
        var in = new SlotCalculator.Input(MONDAY, SAIGON, EIGHT_TO_FIVE, 45, 0, 15, THREE_BAYS, THREE_TECHS,
                List.of(), List.of(), LONG_BEFORE);

        List<Slot> slots = SlotCalculator.calculate(in);

        assertThat(slots.get(slots.size() - 1).start()).isEqualTo(at(16, 15));
    }

    @Test
    void oneBusyBayDoesNotBlockAnythingWhileAnotherBayIsFree() {
        var busy = List.of(booked(1, 10, 9, 0));

        assertThat(SlotCalculator.calculate(input(THREE_BAYS, THREE_TECHS, busy))).hasSize(30);
    }

    @Test
    void whenEveryBayIsBusyNothingIsOfferedUntilTheEarliestBayIsReleasedAfterItsBuffer() {
        // three bays used 09:00-10:30 (released 10:45); the technicians in play are different people
        var busy = List.of(booked(1, TECH_NOT_IN_PLAY, 9, 0), booked(2, TECH_NOT_IN_PLAY, 9, 0),
                booked(3, TECH_NOT_IN_PLAY, 9, 0));

        List<Instant> starts = starts(SlotCalculator.calculate(input(THREE_BAYS, THREE_TECHS, busy)));

        assertThat(starts).doesNotContain(at(8, 0), at(10, 15), at(10, 30));
        assertThat(starts.get(0)).isEqualTo(at(10, 45));
    }

    @Test
    void whenEveryTechnicianIsBusyNothingIsOfferedUntilTheyFinishTheWorkWithoutAnyBuffer() {
        var busy = List.of(booked(BAY_NOT_IN_PLAY, 10, 9, 0), booked(BAY_NOT_IN_PLAY, 11, 9, 0),
                booked(BAY_NOT_IN_PLAY, 12, 9, 0));

        List<Instant> starts = starts(SlotCalculator.calculate(input(THREE_BAYS, THREE_TECHS, busy)));

        assertThat(starts).doesNotContain(at(8, 0), at(10, 15));
        assertThat(starts.get(0)).isEqualTo(at(10, 30));                 // technicians are free the moment work ends
    }

    @Test
    void theBufferBlocksTheBayButNotTheTechnician() {
        // one bay, one technician, busy 09:00-10:30 with the bay held until 10:45
        var busy = List.of(booked(1, 10, 9, 0));

        List<Instant> oneBay = starts(SlotCalculator.calculate(input(List.of(1L), List.of(10L), busy)));
        List<Instant> twoBays = starts(SlotCalculator.calculate(input(List.of(1L, 2L), List.of(10L), busy)));

        assertThat(oneBay).doesNotContain(at(10, 30));                   // technician free, but the only bay is not
        assertThat(oneBay.get(0)).isEqualTo(at(10, 45));
        assertThat(twoBays).contains(at(10, 30));                        // a second bay lets the technician continue
    }

    @Test
    void backToBackAppointmentsDoNotConflictBecauseIntervalsAreHalfOpen() {
        var in = new SlotCalculator.Input(MONDAY, SAIGON, EIGHT_TO_FIVE, 45, 0, 15, List.of(1L), List.of(10L),
                List.of(new AppointmentWindow(1, 10, 500, at(9, 0), at(9, 45), at(9, 45))), List.of(), LONG_BEFORE);

        List<Instant> starts = starts(SlotCalculator.calculate(in));

        assertThat(starts).contains(at(8, 15), at(9, 45));              // 08:15 ends at 09:00, 09:45 starts at 09:45
        assertThat(starts).doesNotContain(at(8, 30), at(9, 0), at(9, 30));
    }

    @Test
    void theVehiclesOwnAppointmentRemovesOverlappingStarts() {
        var vehicleBusy = List.of(new TimeWindow(at(9, 0), at(10, 30)));
        var in = new SlotCalculator.Input(MONDAY, SAIGON, EIGHT_TO_FIVE, WORK, BUFFER, 15, THREE_BAYS, THREE_TECHS,
                List.of(), vehicleBusy, LONG_BEFORE);

        List<Instant> starts = starts(SlotCalculator.calculate(in));

        assertThat(starts).doesNotContain(at(8, 0), at(9, 0), at(10, 15));
        assertThat(starts.get(0)).isEqualTo(at(10, 30));
    }

    @Test
    void aStartIsNeverOfferedAtOrBeforeNow() {
        var in = new SlotCalculator.Input(MONDAY, SAIGON, EIGHT_TO_FIVE, WORK, BUFFER, 15, THREE_BAYS, THREE_TECHS,
                List.of(), List.of(), at(10, 0));

        List<Instant> starts = starts(SlotCalculator.calculate(in));

        assertThat(starts).doesNotContain(at(10, 0));                    // strictly after now
        assertThat(starts.get(0)).isEqualTo(at(10, 15));
    }

    @Test
    void whenThereAreNoCandidateResourcesNothingIsOffered() {
        assertThat(SlotCalculator.calculate(input(List.of(), THREE_TECHS, List.of()))).isEmpty();
        assertThat(SlotCalculator.calculate(input(THREE_BAYS, List.of(), List.of()))).isEmpty();
    }

    @Test
    void aRaggedOpeningTimeIsRoundedUpToTheNextGranularityBoundary() {
        var in = new SlotCalculator.Input(MONDAY, SAIGON, new WorkingHours(LocalTime.of(8, 10), LocalTime.of(17, 0)),
                WORK, BUFFER, 15, THREE_BAYS, THREE_TECHS, List.of(), List.of(), LONG_BEFORE);

        assertThat(SlotCalculator.calculate(in).get(0).start()).isEqualTo(at(8, 15));
    }

    @Test
    void granularityControlsTheSpacingOfStarts() {
        var in = new SlotCalculator.Input(MONDAY, SAIGON, EIGHT_TO_FIVE, WORK, BUFFER, 30, THREE_BAYS, THREE_TECHS,
                List.of(), List.of(), LONG_BEFORE);

        assertThat(SlotCalculator.calculate(in)).hasSize(15);            // 08:00, 08:30 ... 15:00
    }

    @Test
    void alignmentFollowsLocalTimeEvenWhenTheOffsetIsNotWholeHours() {
        ZoneId kolkata = ZoneId.of("Asia/Kolkata");                      // UTC+05:30
        LocalDate tuesday = LocalDate.of(2031, 3, 4);
        var in = new SlotCalculator.Input(tuesday, kolkata,
                new WorkingHours(LocalTime.of(9, 0), LocalTime.of(18, 0)), WORK, BUFFER, 15, List.of(1L),
                List.of(10L), List.of(), List.of(), LONG_BEFORE);

        List<Slot> slots = SlotCalculator.calculate(in);

        assertThat(slots.get(0).start()).isEqualTo(Instant.parse("2031-03-04T03:30:00Z"));   // 09:00 IST
        assertThat(slots).allSatisfy(s -> assertThat(s.start().atZone(kolkata).getMinute() % 15).isZero());
    }

    @Test
    void aLocalTimeSkippedByADaylightSavingJumpIsNeverOfferedAndNeverDuplicated() {
        ZoneId newYork = ZoneId.of("America/New_York");
        LocalDate springForward = LocalDate.of(2031, 3, 9);              // 02:00 jumps to 03:00 that day
        var in = new SlotCalculator.Input(springForward, newYork,
                new WorkingHours(LocalTime.of(1, 0), LocalTime.of(5, 0)), 30, 0, 60, List.of(1L), List.of(10L),
                List.of(), List.of(), LONG_BEFORE);

        List<Slot> slots = SlotCalculator.calculate(in);

        assertThat(slots).extracting(s -> s.start().atZone(newYork).toLocalTime())
                .containsExactly(LocalTime.of(1, 0), LocalTime.of(3, 0), LocalTime.of(4, 0));
        assertThat(slots).extracting(Slot::start).doesNotHaveDuplicates();
        assertThat(slots.get(0).start().atZone(newYork).getOffset()).isEqualTo(ZoneOffset.ofHours(-5));   // before
        assertThat(slots.get(1).start().atZone(newYork).getOffset()).isEqualTo(ZoneOffset.ofHours(-4));   // after
    }
}
