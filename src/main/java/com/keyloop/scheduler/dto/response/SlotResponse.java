package com.keyloop.scheduler.dto.response;

import java.time.OffsetDateTime;

/** A bookable start time, with the offset of the dealership's local time zone. */
public record SlotResponse(OffsetDateTime startAt, OffsetDateTime endAt) {
}
