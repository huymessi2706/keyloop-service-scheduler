package com.keyloop.scheduler.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.keyloop.scheduler.model.AppointmentWindow;

/**
 * Which bays and technicians are free for an interval, and in what order to try them. Pure functions.
 * The overlap rule itself lives in {@code TimeWindow}, shared with the availability calculation.
 */
final class ResourceMatcher {

    private ResourceMatcher() {
    }

    /** Bays with no overlapping booking until the end of the buffer, lowest id first (A14). */
    static List<Long> freeBays(List<Long> bayIds, List<AppointmentWindow> busy, Instant start, Instant bayRelease) {
        return bayIds.stream()
                .filter(bay -> busy.stream().filter(w -> w.bayId() == bay)
                        .noneMatch(w -> w.bayWindow().overlaps(start, bayRelease)))
                .sorted()
                .toList();
    }

    /**
     * Technicians with no overlapping booking, the one with the least confirmed work that day first, then by id
     * (A14). Spreading the load keeps one technician from always getting the work.
     */
    static List<Long> freeTechniciansByWorkload(List<Long> technicianIds, List<AppointmentWindow> busy,
                                                Instant start, Instant end) {
        Map<Long, Long> minutesOfWork = new HashMap<>();
        for (AppointmentWindow w : busy) {
            minutesOfWork.merge(w.technicianId(), Duration.between(w.startAt(), w.endAt()).toMinutes(), Long::sum);
        }
        return technicianIds.stream()
                .filter(tech -> busy.stream().filter(w -> w.technicianId() == tech)
                        .noneMatch(w -> w.technicianWindow().overlaps(start, end)))
                .sorted(Comparator.<Long>comparingLong(tech -> minutesOfWork.getOrDefault(tech, 0L))
                        .thenComparingLong(tech -> tech))
                .toList();
    }
}
