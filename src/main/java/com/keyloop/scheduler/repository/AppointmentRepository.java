package com.keyloop.scheduler.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.keyloop.scheduler.model.AppointmentWindow;
import com.keyloop.scheduler.model.TimeWindow;

/** Read-side queries over appointments. Writes (booking, cancelling) arrive with their own endpoints. */
@Repository
public class AppointmentRepository {

    private final JdbcClient jdbc;

    AppointmentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Confirmed appointments of a dealership that touch [from, to). Served by the partial index
     * {@code idx_appointment_dealership_start}.
     */
    public List<AppointmentWindow> findConfirmedWindows(long dealershipId, Instant from, Instant to) {
        return jdbc.sql("""
                        SELECT service_bay_id, technician_id, vehicle_id, start_at, end_at, bay_release_at
                        FROM appointment
                        WHERE dealership_id = :dealershipId AND status = 'CONFIRMED'
                          AND start_at < :to AND bay_release_at > :from""")
                .param("dealershipId", dealershipId)
                .param("from", utc(from))
                .param("to", utc(to))
                .query(AppointmentRepository::toWindow)
                .list();
    }

    /** Confirmed appointments of one vehicle (at any dealership) that touch [from, to). */
    public List<TimeWindow> findVehicleWindows(long vehicleId, Instant from, Instant to) {
        return jdbc.sql("""
                        SELECT start_at, end_at FROM appointment
                        WHERE vehicle_id = :vehicleId AND status = 'CONFIRMED'
                          AND start_at < :to AND end_at > :from""")
                .param("vehicleId", vehicleId)
                .param("from", utc(from))
                .param("to", utc(to))
                .query((rs, n) -> new TimeWindow(instant(rs, "start_at"), instant(rs, "end_at")))
                .list();
    }

    private static AppointmentWindow toWindow(ResultSet rs, int rowNum) throws SQLException {
        return new AppointmentWindow(rs.getLong("service_bay_id"), rs.getLong("technician_id"),
                rs.getLong("vehicle_id"), instant(rs, "start_at"), instant(rs, "end_at"),
                instant(rs, "bay_release_at"));
    }

    // The PostgreSQL driver maps TIMESTAMPTZ to OffsetDateTime, not to Instant.
    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }
}
