package com.keyloop.scheduler.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-side access to customers and vehicles. Their management is out of scope (A12). */
@Repository
public class CustomerRepository {

    private final JdbcClient jdbc;

    CustomerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean vehicleExists(long vehicleId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM vehicle WHERE id = :id)")
                .param("id", vehicleId)
                .query(Boolean.class)
                .single();
    }
}
