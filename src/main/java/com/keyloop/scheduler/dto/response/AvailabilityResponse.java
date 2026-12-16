package com.keyloop.scheduler.dto.response;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import com.keyloop.scheduler.model.Availability;

/** The JSON contract of {@code GET /api/v1/availability} (docs/04-api-design.md section 3). */
public record AvailabilityResponse(long dealershipId, long serviceTypeId, LocalDate date, String timeZone,
                                   int durationMinutes, int bufferMinutes, int slotGranularityMinutes,
                                   List<SlotResponse> slots) {

    public record SlotResponse(OffsetDateTime startAt, OffsetDateTime endAt) {
    }

    public static AvailabilityResponse from(Availability a) {
        var zone = a.dealership().timeZone();
        List<SlotResponse> slots = a.slots().stream()
                .map(s -> new SlotResponse(s.start().atZone(zone).toOffsetDateTime(),
                        s.end().atZone(zone).toOffsetDateTime()))
                .toList();
        return new AvailabilityResponse(a.dealership().id(), a.serviceType().id(), a.date(), zone.getId(),
                a.serviceType().durationMinutes(), a.serviceType().bufferMinutes(), a.slotGranularityMinutes(), slots);
    }
}
