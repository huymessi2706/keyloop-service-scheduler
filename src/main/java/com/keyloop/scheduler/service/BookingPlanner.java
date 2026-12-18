package com.keyloop.scheduler.service;

import java.time.Clock;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.config.BookingProperties;
import com.keyloop.scheduler.exception.ServiceNotAvailableAtDealershipException;
import com.keyloop.scheduler.exception.SlotUnavailableException;
import com.keyloop.scheduler.exception.VehicleAlreadyBookedException;
import com.keyloop.scheduler.model.AppointmentWindow;
import com.keyloop.scheduler.model.BookingCommand;
import com.keyloop.scheduler.model.BookingPlan;
import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.repository.AppointmentRepository;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * Validates a booking request and works out which bays and technicians are worth trying. Read-only: it writes
 * nothing, and what it finds can be out of date a moment later, which is why the database has the last word.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@Service
@Transactional(readOnly = true)
public class BookingPlanner {

    private final CatalogService catalog;
    private final AppointmentRepository appointments;
    private final BookingProperties properties;
    private final Clock clock;

    public BookingPlan plan(BookingCommand command) {
        Dealership dealership = catalog.getDealership(command.dealershipId());              // 404
        ServiceType serviceType = catalog.getServiceType(command.serviceTypeId());          // 404
        BookingRules.Timing timing = BookingRules.validate(command.startAt(), dealership, serviceType,   // 422
                clock.instant(), properties.slotGranularityMinutes(), properties.maxDaysAhead());

        List<Long> bayIds = catalog.getActiveBayIds(command.dealershipId(), serviceType.requiredBayTypeId());
        List<Long> technicianIds = catalog.getQualifiedTechnicianIds(command.dealershipId(), serviceType.id());
        if (bayIds.isEmpty() || technicianIds.isEmpty()) {
            throw new ServiceNotAvailableAtDealershipException("Dealership " + command.dealershipId()
                    + " cannot perform '" + serviceType.code() + "': it has "
                    + (bayIds.isEmpty() ? "no active bay of the required type" : "no active qualified technician"));
        }

        if (!appointments.findVehicleWindows(command.vehicleId(), timing.start(), timing.end()).isEmpty()) {
            throw new VehicleAlreadyBookedException("Vehicle " + command.vehicleId()
                    + " already has an appointment overlapping " + timing.startLocal());
        }

        List<AppointmentWindow> busy = appointments.findConfirmedWindows(command.dealershipId(), timing.openAt(),
                timing.closeAt());
        List<Long> freeBays = ResourceMatcher.freeBays(bayIds, busy, timing.start(), timing.bayRelease());
        List<Long> freeTechnicians = ResourceMatcher.freeTechniciansByWorkload(technicianIds, busy, timing.start(),
                timing.end());
        if (freeBays.isEmpty() || freeTechnicians.isEmpty()) {
            throw new SlotUnavailableException("No " + (freeBays.isEmpty() ? "bay" : "qualified technician")
                    + " is free for " + timing.startLocal() + " (" + serviceType.durationMinutes() + " minutes)");
        }
        return new BookingPlan(timing, freeBays, freeTechnicians);
    }
}
