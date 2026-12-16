package com.keyloop.scheduler.catalog;

import java.time.LocalTime;

/** Opening hours of one weekday, in the dealership's local time. */
public record WorkingHours(LocalTime open, LocalTime close) {
}
