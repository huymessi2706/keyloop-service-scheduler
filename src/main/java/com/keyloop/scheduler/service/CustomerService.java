package com.keyloop.scheduler.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.repository.VehicleRepository;

/** Customer-related lookups. Customer and vehicle management itself is out of scope (A12). */
@Service
@Transactional(readOnly = true)
public class CustomerService {

    private final VehicleRepository vehicles;

    CustomerService(VehicleRepository vehicles) {
        this.vehicles = vehicles;
    }

    public void requireVehicle(long vehicleId) {
        if (!vehicles.existsById(vehicleId)) {
            throw new ResourceNotFoundException("Vehicle", vehicleId);
        }
    }
}
