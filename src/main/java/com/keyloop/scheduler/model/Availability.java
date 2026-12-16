package com.keyloop.scheduler.model;

import java.time.LocalDate;
import java.util.List;


/** The answer of the availability use case, independent of how it is serialised. */
public record Availability(Dealership dealership, ServiceType serviceType, LocalDate date,
                           int slotGranularityMinutes, List<Slot> slots) {
}
