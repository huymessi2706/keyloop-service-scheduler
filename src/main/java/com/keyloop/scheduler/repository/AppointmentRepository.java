package com.keyloop.scheduler.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.keyloop.scheduler.entity.AppointmentEntity;
import com.keyloop.scheduler.model.AppointmentWindow;
import com.keyloop.scheduler.model.TimeWindow;

public interface AppointmentRepository extends JpaRepository<AppointmentEntity, UUID> {

    /**
     * What confirmed appointments of a dealership occupy within [from, to). Projects straight into the read-model
     * record, so no entity is materialised for a query that only needs six columns. Served by the partial index
     * {@code idx_appointment_dealership_start}.
     */
    @Query("""
            select new com.keyloop.scheduler.model.AppointmentWindow(
                a.serviceBayId, a.technicianId, a.vehicleId, a.startAt, a.endAt, a.bayReleaseAt)
            from AppointmentEntity a
            where a.dealershipId = :dealershipId
              and a.status = com.keyloop.scheduler.model.AppointmentStatus.CONFIRMED
              and a.startAt < :to and a.bayReleaseAt > :from""")
    List<AppointmentWindow> findConfirmedWindows(@Param("dealershipId") long dealershipId,
                                                 @Param("from") Instant from, @Param("to") Instant to);

    /** Confirmed appointments of one vehicle (at any dealership) that touch [from, to). */
    @Query("""
            select new com.keyloop.scheduler.model.TimeWindow(a.startAt, a.endAt)
            from AppointmentEntity a
            where a.vehicleId = :vehicleId
              and a.status = com.keyloop.scheduler.model.AppointmentStatus.CONFIRMED
              and a.startAt < :to and a.endAt > :from""")
    List<TimeWindow> findVehicleWindows(@Param("vehicleId") long vehicleId,
                                        @Param("from") Instant from, @Param("to") Instant to);
}
