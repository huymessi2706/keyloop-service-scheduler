package com.keyloop.scheduler.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.keyloop.scheduler.model.WorkingHours;
import com.keyloop.scheduler.model.AppointmentWindow;
import com.keyloop.scheduler.model.TimeWindow;
import com.keyloop.scheduler.model.Slot;

/**
 * The availability rule, as a pure function: no Spring, no database, no clock. That is what makes it cheap to
 * test exhaustively.
 *
 * <p>A start time is bookable when (assumptions A2 to A10, see docs/00):
 * <ol>
 *   <li>it is on a granularity boundary in the dealership's local time and strictly after {@code now};</li>
 *   <li>the whole appointment, <b>buffer included</b>, ends within the day's working hours;</li>
 *   <li>at least one candidate bay is free from the start until {@code end + buffer};</li>
 *   <li>at least one candidate technician is free from the start until {@code end};</li>
 *   <li>the vehicle, if given, has no other confirmed appointment overlapping {@code [start, end)}.</li>
 * </ol>
 * Intervals are half-open, so back-to-back appointments never conflict (A8).
 *
 * <p>Bay and technician are independent resources, so each slot is decided independently; the concrete
 * (bay, technician) pair is chosen at booking time.
 */
public final class SlotCalculator {

    private SlotCalculator() {
    }

    public record Input(LocalDate date, ZoneId zone, WorkingHours hours, int durationMinutes, int bufferMinutes,
                        int granularityMinutes, List<Long> bayIds, List<Long> technicianIds,
                        List<AppointmentWindow> busy, List<TimeWindow> vehicleBusy, Instant now) {
    }

    public static List<Slot> calculate(Input in) {
        Map<Long, List<AppointmentWindow>> busyByBay = in.busy().stream()
                .collect(Collectors.groupingBy(AppointmentWindow::bayId));
        Map<Long, List<AppointmentWindow>> busyByTechnician = in.busy().stream()
                .collect(Collectors.groupingBy(AppointmentWindow::technicianId));

        Instant closeAt = in.date().atTime(in.hours().close()).atZone(in.zone()).toInstant();
        int openMinute = (in.hours().open().toSecondOfDay() + 59) / 60;            // round a ragged opening time up
        int firstMinute = ((openMinute + in.granularityMinutes() - 1) / in.granularityMinutes())
                * in.granularityMinutes();

        List<Slot> slots = new ArrayList<>();
        for (int minute = firstMinute; minute < 24 * 60; minute += in.granularityMinutes()) {
            LocalDateTime local = in.date().atStartOfDay().plusMinutes(minute);
            if (in.zone().getRules().getValidOffsets(local).isEmpty()) {
                continue;                                                            // local time skipped by a DST jump
            }
            Instant start = local.atZone(in.zone()).toInstant();
            Instant end = start.plusSeconds(in.durationMinutes() * 60L);
            Instant bayRelease = end.plusSeconds(in.bufferMinutes() * 60L);
            if (bayRelease.isAfter(closeAt)) {
                break;                                                               // later starts only end later
            }
            if (!start.isAfter(in.now())) {
                continue;                                                            // never offer the past
            }
            if (hasFreeBay(in.bayIds(), busyByBay, start, bayRelease)
                    && hasFreeTechnician(in.technicianIds(), busyByTechnician, start, end)
                    && vehicleIsFree(in.vehicleBusy(), start, end)) {
                slots.add(new Slot(start, end));
            }
        }
        return slots;
    }

    private static boolean hasFreeBay(List<Long> bayIds, Map<Long, List<AppointmentWindow>> busyByBay,
                                      Instant start, Instant bayRelease) {
        return bayIds.stream().anyMatch(bay -> busyByBay.getOrDefault(bay, List.of()).stream()
                .noneMatch(w -> new TimeWindow(w.startAt(), w.bayReleaseAt()).overlaps(start, bayRelease)));
    }

    private static boolean hasFreeTechnician(List<Long> technicianIds,
                                             Map<Long, List<AppointmentWindow>> busyByTechnician,
                                             Instant start, Instant end) {
        return technicianIds.stream().anyMatch(tech -> busyByTechnician.getOrDefault(tech, List.of()).stream()
                .noneMatch(w -> new TimeWindow(w.startAt(), w.endAt()).overlaps(start, end)));
    }

    private static boolean vehicleIsFree(List<TimeWindow> vehicleBusy, Instant start, Instant end) {
        return vehicleBusy.stream().noneMatch(w -> w.overlaps(start, end));
    }
}
