package com.keyloop.scheduler.repository;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.model.WorkingHours;

/** Read-side access to reference data. Plain SQL: these are small lookups, no entity graph needed. */
@Repository
public class CatalogRepository {

    private final JdbcClient jdbc;

    CatalogRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Dealership> findDealership(long id) {
        return jdbc.sql("SELECT id, name, time_zone FROM dealership WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Dealership(rs.getLong("id"), rs.getString("name"),
                        ZoneId.of(rs.getString("time_zone"))))
                .optional();
    }

    public Optional<WorkingHours> findWorkingHours(long dealershipId, DayOfWeek day) {
        return jdbc.sql("""
                        SELECT open_time, close_time FROM dealership_working_hours
                        WHERE dealership_id = :dealershipId AND day_of_week = :day""")
                .param("dealershipId", dealershipId)
                .param("day", day.getValue())          // ISO: Monday = 1, same as the schema
                .query((rs, n) -> new WorkingHours(rs.getObject("open_time", LocalTime.class),
                        rs.getObject("close_time", LocalTime.class)))
                .optional();
    }

    public Optional<ServiceType> findServiceType(long id) {
        return jdbc.sql("""
                        SELECT id, code, name, duration_minutes, buffer_minutes, required_bay_type_id
                        FROM service_type WHERE id = :id""")
                .param("id", id)
                .query((rs, n) -> new ServiceType(rs.getLong("id"), rs.getString("code"), rs.getString("name"),
                        rs.getInt("duration_minutes"), rs.getInt("buffer_minutes"), rs.getLong("required_bay_type_id")))
                .optional();
    }

    public List<Long> findActiveBayIds(long dealershipId, long bayTypeId) {
        return jdbc.sql("""
                        SELECT id FROM service_bay
                        WHERE dealership_id = :dealershipId AND bay_type_id = :bayTypeId AND active
                        ORDER BY id""")
                .param("dealershipId", dealershipId)
                .param("bayTypeId", bayTypeId)
                .query(Long.class)
                .list();
    }

    public List<Long> findQualifiedTechnicianIds(long dealershipId, long serviceTypeId) {
        return jdbc.sql("""
                        SELECT t.id FROM technician t
                        JOIN technician_qualification q ON q.technician_id = t.id
                        WHERE t.dealership_id = :dealershipId AND t.active AND q.service_type_id = :serviceTypeId
                        ORDER BY t.id""")
                .param("dealershipId", dealershipId)
                .param("serviceTypeId", serviceTypeId)
                .query(Long.class)
                .list();
    }
}
