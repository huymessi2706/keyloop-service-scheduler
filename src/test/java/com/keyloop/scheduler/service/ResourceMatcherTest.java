package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.keyloop.scheduler.model.AppointmentWindow;

class ResourceMatcherTest {

    private static final Instant NINE = Instant.parse("2031-03-03T02:00:00Z");
    private static final Instant TEN_THIRTY = NINE.plusSeconds(90 * 60);
    private static final Instant TEN_FORTY_FIVE = TEN_THIRTY.plusSeconds(15 * 60);

    /** A confirmed appointment 09:00-10:30 whose bay is held until 10:45. */
    private static AppointmentWindow booked(long bay, long technician) {
        return new AppointmentWindow(bay, technician, 500 + bay, NINE, TEN_THIRTY, TEN_FORTY_FIVE);
    }

    private static AppointmentWindow bookedFor(long bay, long technician, long minutes) {
        return new AppointmentWindow(bay, technician, 600 + technician, NINE.minusSeconds(86_400),
                NINE.minusSeconds(86_400).plusSeconds(minutes * 60), NINE.minusSeconds(86_400).plusSeconds(minutes * 60));
    }

    // ------------------------------------------------------------------ bays

    @Test
    void aBayWithAnOverlappingBookingIsNotFree() {
        List<Long> free = ResourceMatcher.freeBays(List.of(1L, 2L, 3L), List.of(booked(2, 10)), NINE.plusSeconds(1800),
                NINE.plusSeconds(7200));

        assertThat(free).containsExactly(1L, 3L);
    }

    @Test
    void theBayBufferKeepsTheBayBusyAfterTheWorkEnds() {
        List<AppointmentWindow> busy = List.of(booked(1, 10));

        // work ended at 10:30 but the bay is held to 10:45
        assertThat(ResourceMatcher.freeBays(List.of(1L), busy, TEN_THIRTY, TEN_THIRTY.plusSeconds(3600))).isEmpty();
        assertThat(ResourceMatcher.freeBays(List.of(1L), busy, TEN_FORTY_FIVE, TEN_FORTY_FIVE.plusSeconds(3600)))
                .containsExactly(1L);
    }

    @Test
    void baysAreTriedLowestIdFirst() {
        assertThat(ResourceMatcher.freeBays(List.of(7L, 3L, 5L), List.of(), NINE, TEN_FORTY_FIVE))
                .containsExactly(3L, 5L, 7L);
    }

    // ------------------------------------------------------------------ technicians

    @Test
    void aTechnicianIsFreeTheMomentTheWorkEndsWithoutTheBuffer() {
        List<AppointmentWindow> busy = List.of(booked(1, 10));

        assertThat(ResourceMatcher.freeTechniciansByWorkload(List.of(10L), busy, TEN_THIRTY,
                TEN_THIRTY.plusSeconds(3600))).containsExactly(10L);
        assertThat(ResourceMatcher.freeTechniciansByWorkload(List.of(10L), busy, TEN_THIRTY.minusSeconds(1),
                TEN_THIRTY.plusSeconds(3600))).isEmpty();
    }

    @Test
    void theTechnicianWithTheLeastWorkThatDayComesFirst() {
        // 10 has 240 minutes booked earlier, 11 has 60, 12 has none
        List<AppointmentWindow> busy = List.of(bookedFor(1, 10, 240), bookedFor(2, 11, 60));

        assertThat(ResourceMatcher.freeTechniciansByWorkload(List.of(10L, 11L, 12L), busy, NINE, TEN_THIRTY))
                .containsExactly(12L, 11L, 10L);
    }

    @Test
    void equalWorkIsBrokenByTheLowestId() {
        assertThat(ResourceMatcher.freeTechniciansByWorkload(List.of(12L, 10L, 11L), List.of(), NINE, TEN_THIRTY))
                .containsExactly(10L, 11L, 12L);
    }

    @Test
    void aBusyTechnicianIsLeftOutWhateverTheirWorkload() {
        List<AppointmentWindow> busy = List.of(booked(1, 10));

        assertThat(ResourceMatcher.freeTechniciansByWorkload(List.of(10L, 11L), busy, NINE, TEN_THIRTY))
                .containsExactly(11L);
    }

    @Test
    void noCandidatesMeansNoFreeOnes() {
        assertThat(ResourceMatcher.freeBays(List.of(), List.of(), NINE, TEN_THIRTY)).isEmpty();
        assertThat(ResourceMatcher.freeTechniciansByWorkload(List.of(), List.of(), NINE, TEN_THIRTY)).isEmpty();
    }
}
