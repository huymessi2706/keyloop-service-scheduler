package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.exception.ResourceNotFoundException;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CustomerServiceIT {

    @Autowired CustomerService customers;
    @Autowired JdbcClient jdbc;

    @Test
    void anExistingVehicleIsAccepted() {
        long id = jdbc.sql("SELECT id FROM vehicle WHERE vin = '1HGCM82633A004352'").query(Long.class).single();

        assertThatCode(() -> customers.requireVehicle(id)).doesNotThrowAnyException();
    }

    @Test
    void anUnknownVehicleIsNotFound() {
        assertThatThrownBy(() -> customers.requireVehicle(999_999))
                .isInstanceOf(ResourceNotFoundException.class).hasMessage("Vehicle 999999 was not found");
    }
}
