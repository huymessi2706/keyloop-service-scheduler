package com.keyloop.scheduler.scheduling.availability;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.catalog.CatalogService;
import com.keyloop.scheduler.catalog.Dealership;
import com.keyloop.scheduler.catalog.ServiceType;
import com.keyloop.scheduler.catalog.WorkingHours;
import com.keyloop.scheduler.common.error.InvalidBookingRequestException;
import com.keyloop.scheduler.common.error.ServiceNotAvailableAtDealershipException;
import com.keyloop.scheduler.config.BookingProperties;
import com.keyloop.scheduler.customer.CustomerService;
import com.keyloop.scheduler.scheduling.AppointmentRepository;
import com.keyloop.scheduler.scheduling.AppointmentWindow;
import com.keyloop.scheduler.scheduling.TimeWindow;

/**
 * Use case: which start times could this service be booked at? The answer is advisory; booking re-validates
 * against the database constraints (docs/01-system-design.md section 4).
 *
 * <p>Read-only transaction: both appointment queries see one consistent snapshot.
 */
@Service
@Transactional(readOnly = true)
public class AvailabilityService {

    private final CatalogService catalog;
    private final CustomerService customers;
    private final AppointmentRepository appointments;
    private final BookingProperties properties;
    private final Clock clock;

    AvailabilityService(CatalogService catalog, CustomerService customers, AppointmentRepository appointments,
                        BookingProperties properties, Clock clock) {
        this.catalog = catalog;
        this.customers = customers;
        this.appointments = appointments;
        this.properties = properties;
        this.clock = clock;
    }

    public Availability getAvailability(long dealershipId, long serviceTypeId, LocalDate date, Long vehicleId) {
        Dealership dealership = catalog.getDealership(dealershipId);               // 404
        ServiceType serviceType = catalog.getServiceType(serviceTypeId);           // 404
        if (vehicleId != null) {
            customers.requireVehicle(vehicleId);                                   // 404
        }
        validateDate(date, dealership);                                            // 422

        List<Long> bayIds = catalog.getActiveBayIds(dealershipId, serviceType.requiredBayTypeId());
        List<Long> technicianIds = catalog.getQualifiedTechnicianIds(dealershipId, serviceTypeId);
        if (bayIds.isEmpty() || technicianIds.isEmpty()) {
            throw new ServiceNotAvailableAtDealershipException("Dealership " + dealershipId + " cannot perform '"
                    + serviceType.code() + "': it has " + (bayIds.isEmpty() ? "no active bay of the required type"
                    : "no active qualified technician"));
        }

        Optional<WorkingHours> hours = catalog.getWorkingHours(dealershipId, date.getDayOfWeek());
        if (hours.isEmpty()) {
            return result(dealership, serviceType, date, List.of());               // closed that weekday
        }

        Instant dayStart = date.atTime(hours.get().open()).atZone(dealership.timeZone()).toInstant();
        Instant dayEnd = date.atTime(hours.get().close()).atZone(dealership.timeZone()).toInstant();
        List<AppointmentWindow> busy = appointments.findConfirmedWindows(dealershipId, dayStart, dayEnd);
        List<TimeWindow> vehicleBusy = vehicleId == null ? List.of()
                : appointments.findVehicleWindows(vehicleId, dayStart, dayEnd);

        List<Slot> slots = SlotCalculator.calculate(new SlotCalculator.Input(date, dealership.timeZone(),
                hours.get(), serviceType.durationMinutes(), serviceType.bufferMinutes(),
                properties.slotGranularityMinutes(), bayIds, technicianIds, busy, vehicleBusy, clock.instant()));
        return result(dealership, serviceType, date, slots);
    }

    /** "Today" is the dealership's local date, not the server's (A5, A9). */
    private void validateDate(LocalDate date, Dealership dealership) {
        LocalDate today = LocalDate.now(clock.withZone(dealership.timeZone()));
        if (date.isBefore(today)) {
            throw new InvalidBookingRequestException("The date " + date + " is in the past");
        }
        if (date.isAfter(today.plusDays(properties.maxDaysAhead()))) {
            throw new InvalidBookingRequestException("The date " + date + " is more than "
                    + properties.maxDaysAhead() + " days ahead");
        }
    }

    private Availability result(Dealership dealership, ServiceType serviceType, LocalDate date, List<Slot> slots) {
        return new Availability(dealership, serviceType, date, properties.slotGranularityMinutes(), slots);
    }
}
