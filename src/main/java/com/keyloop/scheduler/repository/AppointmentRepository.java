package com.keyloop.scheduler.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.keyloop.scheduler.entity.AppointmentEntity;
import com.keyloop.scheduler.model.AppointmentDetails;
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

    /**
     * Takes a transaction-scoped advisory lock: the caller waits here until any other transaction holding the same
     * key has committed or rolled back, and the lock is released automatically at the end of the transaction. Must
     * be called inside a transaction.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) AS locked", nativeQuery = true)
    int lockBookingDay(@Param("key") long key);

    /** One appointment with the names behind its ids, in a single query. */
    @Query("""
            select new com.keyloop.scheduler.model.AppointmentDetails(
                a.id, a.status, a.version,
                c.id, c.fullName,
                v.id, v.vin, v.make, v.model,
                d.id, d.name, d.timeZone,
                s.id, s.code, s.name, s.durationMinutes,
                b.id, b.name,
                t.id, t.fullName,
                a.startAt, a.endAt, a.createdAt)
            from AppointmentEntity a
            join CustomerEntity c on c.id = a.customerId
            join VehicleEntity v on v.id = a.vehicleId
            join DealershipEntity d on d.id = a.dealershipId
            join ServiceTypeEntity s on s.id = a.serviceTypeId
            join ServiceBayEntity b on b.id = a.serviceBayId
            join TechnicianEntity t on t.id = a.technicianId
            where a.id = :id""")
    Optional<AppointmentDetails> findDetails(@Param("id") UUID id);
}
