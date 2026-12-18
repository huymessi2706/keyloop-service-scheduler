package com.keyloop.scheduler.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.exception.VehicleNotOwnedException;
import com.keyloop.scheduler.repository.CustomerRepository;
import com.keyloop.scheduler.repository.VehicleRepository;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/** Customer-related lookups. Customer and vehicle management itself is out of scope (A12). */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@Service
@Transactional(readOnly = true)
public class CustomerService {

    private final VehicleRepository vehicles;
    private final CustomerRepository customers;

    public void requireVehicle(long vehicleId) {
        if (!vehicles.existsById(vehicleId)) {
            throw new ResourceNotFoundException("Vehicle", vehicleId);
        }
    }

    /**
     * The customer must exist, the vehicle must exist, and the vehicle must be theirs. Until real authentication
     * exists, {@code customerId} is the caller's identity (A12), so booking someone else's vehicle is forbidden.
     */
    public void requireOwnedVehicle(long customerId, long vehicleId) {
        if (!customers.existsById(customerId)) {
            throw new ResourceNotFoundException("Customer", customerId);
        }
        var vehicle = vehicles.findById(vehicleId).orElseThrow(() -> new ResourceNotFoundException("Vehicle", vehicleId));
        if (!vehicle.getCustomerId().equals(customerId)) {
            throw new VehicleNotOwnedException(vehicleId, customerId);
        }
    }
}
