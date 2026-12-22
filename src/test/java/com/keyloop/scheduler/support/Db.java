package com.keyloop.scheduler.support;

import java.time.OffsetDateTime;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Plain-SQL helpers for component tests: look things up in the seed data, create more, and check invariants. */
public final class Db {

    private static final AtomicLong SEQUENCE = new AtomicLong();

    private final JdbcClient jdbc;

    public Db(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Owner(long customerId, long vehicleId) {
    }

    public long id(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    public long dealership(String name) {
        return id("SELECT id FROM dealership WHERE name = ?", name);
    }

    public long serviceType(String code) {
        return id("SELECT id FROM service_type WHERE code = ?", code);
    }

    public long vehicle(String vin) {
        return id("SELECT id FROM vehicle WHERE vin = ?", vin);
    }

    public long customerOfVehicle(long vehicleId) {
        return id("SELECT customer_id FROM vehicle WHERE id = ?", vehicleId);
    }

    public long bay(long dealershipId, String name) {
        return id("SELECT id FROM service_bay WHERE dealership_id = ? AND name = ?", dealershipId, name);
    }

    public long technician(String fullName) {
        return id("SELECT id FROM technician WHERE full_name = ?", fullName);
    }

    public long count(String sql, Object... params) {
        return id(sql, params);
    }

    /** Empties the tables that tests write to, keeping the seed data. */
    public void clean() {
        jdbc.sql("DELETE FROM idempotency_key").update();
        jdbc.sql("DELETE FROM appointment").update();
    }

    /** A new customer who owns one new vehicle, so many different people can book at the same time. */
    public Owner newOwner() {
        long n = SEQUENCE.incrementAndGet();
        long customer = jdbc.sql("INSERT INTO customer (full_name, email) VALUES (?, ?) RETURNING id")
                .params("Load Customer " + n, "load" + n + "@example.com").query(Long.class).single();
        long vehicle = jdbc.sql("INSERT INTO vehicle (customer_id, vin, make, model) VALUES (?, ?, 'Test', 'Car') RETURNING id")
                .params(customer, String.format("TESTVAN%010d", n)).query(Long.class).single();
        return new Owner(customer, vehicle);
    }

    /** Inserts a confirmed (or other status) FULL_SERVICE-style appointment straight into the table. */
    public void insertAppointment(long dealership, long vehicle, long bay, long technician, String serviceCode,
                                  String startIso, String status) {
        OffsetDateTime start = OffsetDateTime.parse(startIso);
        jdbc.sql("""
                INSERT INTO appointment (customer_id, vehicle_id, dealership_id, service_type_id, service_bay_id,
                                         technician_id, start_at, end_at, bay_release_at, status, created_at, updated_at)
                SELECT v.customer_id, v.id, :dealership, st.id, :bay, :technician, :start,
                       :start + st.duration_minutes * interval '1 minute',
                       :start + (st.duration_minutes + st.buffer_minutes) * interval '1 minute', :status, now(), now()
                FROM vehicle v, service_type st WHERE v.id = :vehicle AND st.code = :service""")
                .param("dealership", dealership).param("bay", bay).param("technician", technician)
                .param("start", start).param("status", status).param("vehicle", vehicle).param("service", serviceCode)
                .update();
    }

    /**
     * The three database invariants, counted: pairs of confirmed appointments that overlap on the same bay, the same
     * technician, or the same vehicle. All three must always be zero.
     */
    public long overlappingPairs() {
        return count("""
                SELECT count(*) FROM appointment a JOIN appointment b
                  ON a.id < b.id AND a.status = 'CONFIRMED' AND b.status = 'CONFIRMED'
                 AND ((a.service_bay_id = b.service_bay_id
                       AND tstzrange(a.start_at, a.bay_release_at, '[)') && tstzrange(b.start_at, b.bay_release_at, '[)'))
                   OR (a.technician_id = b.technician_id
                       AND tstzrange(a.start_at, a.end_at, '[)') && tstzrange(b.start_at, b.end_at, '[)'))
                   OR (a.vehicle_id = b.vehicle_id
                       AND tstzrange(a.start_at, a.end_at, '[)') && tstzrange(b.start_at, b.end_at, '[)')))""");
    }
}
