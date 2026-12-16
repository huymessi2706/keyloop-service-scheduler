package com.keyloop.scheduler.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.repository.CustomerRepository;

/** Customer-related lookups. Customer and vehicle management itself is out of scope (A12). */
@Service
@Transactional(readOnly = true)
public class CustomerService {

    private final CustomerRepository repository;

    CustomerService(CustomerRepository repository) {
        this.repository = repository;
    }

    public void requireVehicle(long vehicleId) {
        if (!repository.vehicleExists(vehicleId)) {
            throw new ResourceNotFoundException("Vehicle", vehicleId);
        }
    }
}
