package com.keyloop.scheduler.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;

import com.keyloop.scheduler.exception.ReplayedFailureException;
import com.keyloop.scheduler.exception.SchedulerException;
import com.keyloop.scheduler.exception.SlotUnavailableException;
import com.keyloop.scheduler.exception.VehicleAlreadyBookedException;
import com.keyloop.scheduler.model.BookingCommand;
import com.keyloop.scheduler.model.BookingPlan;
import com.keyloop.scheduler.model.BookingResult;
import com.keyloop.scheduler.model.IdempotencyDecision;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * Books an appointment: the orchestrator of the whole use case (docs/01-system-design.md sections 3.2 and 4).
 *
 * <p>This class is <b>deliberately not transactional</b>. The work is done by small transactional beans
 * ({@link IdempotencyService}, {@link BookingPlanner}, {@link BookingTransaction}), so that every attempt gets a
 * fresh transaction and the retry loop below can run between them.
 *
 * <p>Order of events: check the customer owns the vehicle; claim the idempotency key (a retry of a finished
 * request ends here); validate and plan; try (bay, technician) pairs one transaction at a time until PostgreSQL
 * accepts one; answer. A request is never allowed to leave its key claimed.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);

    /** Retries allowed for deadlock victims beyond one attempt per candidate. */
    private static final int TRANSIENT_RETRIES = 3;

    private final CustomerService customers;
    private final IdempotencyService idempotency;
    private final BookingPlanner planner;
    private final BookingTransaction transaction;
    private final AppointmentService appointments;
    private final MeterRegistry meters;

    /**
     * Books an appointment and records what happened as metrics: a counter and a timer both tagged with the
     * {@code outcome} (created, replayed, or the error code in lower case such as slot_unavailable).
     */
    public BookingResult book(String idempotencyKey, BookingCommand command) {
        Timer.Sample sample = Timer.start(meters);
        String outcome = "error";
        try {
            BookingResult result = process(idempotencyKey, command);
            outcome = result.replayed() ? "replayed" : "created";
            return result;
        } catch (ReplayedFailureException replay) {
            outcome = "replayed";
            throw replay;
        } catch (SchedulerException known) {
            outcome = known.getErrorCode().name().toLowerCase(Locale.ROOT);
            throw known;
        } finally {
            meters.counter("scheduler.bookings", "outcome", outcome).increment();
            sample.stop(meters.timer("scheduler.booking.duration", "outcome", outcome));
        }
    }

    private BookingResult process(String idempotencyKey, BookingCommand command) {
        customers.requireOwnedVehicle(command.customerId(), command.vehicleId());              // 404 / 403

        IdempotencyDecision decision = idempotency.begin(command.customerId(), idempotencyKey, command.requestHash());
        if (decision instanceof IdempotencyDecision.ReplaySuccess replay) {
            return new BookingResult(appointments.getDetails(replay.appointmentId()), true);
        }
        if (decision instanceof IdempotencyDecision.ReplayFailure replay) {
            throw new ReplayedFailureException(replay.code(), replay.detail());
        }

        try {
            BookingPlan plan = planner.plan(command);                                           // 404 / 409 / 422
            UUID id = reserve(command, idempotencyKey, plan);                                   // 409
            return new BookingResult(appointments.getDetails(id), false);
        } catch (SlotUnavailableException | VehicleAlreadyBookedException conflict) {
            // a business outcome: remember it, so a retry gets the same answer
            idempotency.fail(command.customerId(), idempotencyKey, conflict.getErrorCode(), conflict.getMessage());
            throw conflict;
        } catch (RuntimeException other) {
            // validation errors, missing data, or a real fault: not a stored outcome, give the key back
            releaseQuietly(command.customerId(), idempotencyKey, other);
            throw other;
        }
    }

    /**
     * Tries free (bay, technician) pairs until the database accepts one. A conflict names the resource that was
     * taken, so that one is dropped and the next is tried; a deadlock victim wrote nothing and is simply retried.
     */
    private UUID reserve(BookingCommand command, String idempotencyKey, BookingPlan plan) {
        List<Long> bays = new ArrayList<>(plan.freeBayIds());
        List<Long> technicians = new ArrayList<>(plan.freeTechnicianIds());
        int maxAttempts = bays.size() + technicians.size() + TRANSIENT_RETRIES;

        for (int attempt = 1; attempt <= maxAttempts && !bays.isEmpty() && !technicians.isEmpty(); attempt++) {
            long bay = bays.get(0);
            long technician = technicians.get(0);
            try {
                return transaction.reserve(command, idempotencyKey, plan.timing(), bay, technician);
            } catch (RuntimeException e) {
                BookingConflicts.Kind kind = BookingConflicts.classify(e);
                log.info("Booking attempt {} (bay {}, technician {}) lost: {}", attempt, bay, technician, kind);
                // how often, and how, concurrent requests collide: the first thing to look at under load
                meters.counter("scheduler.booking.conflicts", "kind", kind.name().toLowerCase(Locale.ROOT)).increment();
                switch (kind) {
                    case BAY -> bays.remove(Long.valueOf(bay));
                    case TECHNICIAN -> technicians.remove(Long.valueOf(technician));
                    case VEHICLE -> throw new VehicleAlreadyBookedException("Vehicle " + command.vehicleId()
                            + " already has an appointment overlapping " + plan.timing().startLocal());
                    case TRANSIENT -> pauseBriefly();
                    case NONE -> throw e;
                }
            }
        }
        throw new SlotUnavailableException("No bay and qualified technician is left for "
                + plan.timing().startLocal() + ": it was taken by a concurrent request");
    }

    /** A short random pause so that two deadlock victims do not collide again in lock step. */
    private static void pauseBriefly() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(5, 25));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void releaseQuietly(long customerId, String key, RuntimeException cause) {
        try {
            idempotency.release(customerId, key);
        } catch (RuntimeException releaseFailure) {
            cause.addSuppressed(releaseFailure);        // the original error matters more; the stale claim will expire
        }
    }
}
