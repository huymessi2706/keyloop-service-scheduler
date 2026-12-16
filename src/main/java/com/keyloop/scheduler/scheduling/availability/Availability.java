package com.keyloop.scheduler.scheduling.availability;

import java.time.LocalDate;
import java.util.List;

import com.keyloop.scheduler.catalog.Dealership;
import com.keyloop.scheduler.catalog.ServiceType;

/** The answer of the availability use case, independent of how it is serialised. */
public record Availability(Dealership dealership, ServiceType serviceType, LocalDate date,
                           int slotGranularityMinutes, List<Slot> slots) {
}
