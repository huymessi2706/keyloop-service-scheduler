package com.keyloop.scheduler.service;

import java.time.Clock;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.entity.AppointmentEntity;
import com.keyloop.scheduler.model.BookingCommand;
import com.keyloop.scheduler.repository.AppointmentRepository;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * One attempt to book one specific bay and technician: a single, short transaction.
 *
 * <p>It is a separate bean from {@link BookingService} on purpose. Spring applies {@code @Transactional}
 * through a proxy, so a method calling a {@code @Transactional} method of its own class gets no transaction;
 * and after a constraint violation PostgreSQL marks the transaction aborted, so a retry must start a new one,
 * outside this method.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@Service
public class BookingTransaction {

    private final AppointmentRepository appointments;
    private final IdempotencyService idempotency;
    private final Clock clock;

    /**
     * Inserts the appointment and marks the idempotency key as done, atomically. The exclusion constraints reject
     * the insert if the bay, the technician or the vehicle is already taken for that time; the flush forces that
     * to surface here, not at commit.
     */
    @Transactional
    public UUID reserve(BookingCommand command, String idempotencyKey, BookingRules.Timing timing, long bayId,
                        long technicianId) {
        // Bookings for the same dealership and day queue up here instead of colliding in the database. Without
        // this, concurrent inserts into the three exclusion constraints wait on each other's uncommitted rows and
        // deadlock; PostgreSQL resolves each deadlock only after deadlock_timeout (1 s), so a contended slot cost
        // many seconds per request. The constraints remain the final guard; the lock just removes the pile-up.
        appointments.lockBookingDay(lockKey(command.dealershipId(), timing));

        UUID id = UUID.randomUUID();
        appointments.saveAndFlush(AppointmentEntity.confirmed(id, command.customerId(), command.vehicleId(),
                command.dealershipId(), command.serviceTypeId(), bayId, technicianId, timing.start(), timing.end(),
                timing.bayRelease(), clock.instant()));
        idempotency.complete(command.customerId(), idempotencyKey, id);
        return id;
    }

    /** One key per dealership and local day. A collision between two different days would only cost a wait. */
    static long lockKey(long dealershipId, BookingRules.Timing timing) {
        return dealershipId * 100_000L + timing.date().toEpochDay();
    }
}
