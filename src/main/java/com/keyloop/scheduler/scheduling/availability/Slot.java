package com.keyloop.scheduler.scheduling.availability;

import java.time.Instant;

/** A bookable start time. {@code end} is when the service finishes (the bay buffer is not included). */
public record Slot(Instant start, Instant end) {
}
