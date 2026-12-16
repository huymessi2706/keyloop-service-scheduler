package com.keyloop.scheduler.customer;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.common.error.ResourceNotFoundException;

/** The customer module's public face. Customer and vehicle management itself is out of scope (A12). */
@Service
@Transactional(readOnly = true)
public class CustomerService {

    private final JdbcClient jdbc;

    CustomerService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void requireVehicle(long vehicleId) {
        boolean exists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM vehicle WHERE id = :id)")
                .param("id", vehicleId)
                .query(Boolean.class)
                .single();
        if (!exists) {
            throw new ResourceNotFoundException("Vehicle", vehicleId);
        }
    }
}
