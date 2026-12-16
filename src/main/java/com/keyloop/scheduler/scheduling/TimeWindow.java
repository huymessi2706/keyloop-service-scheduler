package com.keyloop.scheduler.scheduling;

import java.time.Instant;

/** A half-open interval [start, end). */
public record TimeWindow(Instant start, Instant end) {

    public boolean overlaps(Instant otherStart, Instant otherEnd) {
        return start.isBefore(otherEnd) && end.isAfter(otherStart);
    }
}
