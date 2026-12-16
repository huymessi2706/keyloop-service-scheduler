package com.keyloop.scheduler.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class AppointmentWindowTest {

    private static final Instant NINE = Instant.parse("2031-03-03T02:00:00Z");
    private static final AppointmentWindow WINDOW =
            new AppointmentWindow(1, 10, 500, NINE, NINE.plusSeconds(5400), NINE.plusSeconds(6300));

    @Test
    void theBayIsBusyUntilTheBufferEnds() {
        assertThat(WINDOW.bayWindow()).isEqualTo(new TimeWindow(NINE, NINE.plusSeconds(6300)));
    }

    @Test
    void theTechnicianIsBusyOnlyUntilTheWorkEnds() {
        assertThat(WINDOW.technicianWindow()).isEqualTo(new TimeWindow(NINE, NINE.plusSeconds(5400)));
    }

    @Test
    void touchingWindowsDoNotOverlapBecauseIntervalsAreHalfOpen() {
        TimeWindow window = new TimeWindow(NINE, NINE.plusSeconds(3600));

        assertThat(window.overlaps(NINE.plusSeconds(3600), NINE.plusSeconds(7200))).isFalse();
        assertThat(window.overlaps(NINE.minusSeconds(3600), NINE)).isFalse();
        assertThat(window.overlaps(NINE.plusSeconds(3599), NINE.plusSeconds(7200))).isTrue();
    }
}
