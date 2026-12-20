package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import com.keyloop.scheduler.exception.ErrorCode;
import com.keyloop.scheduler.exception.InvalidBookingRequestException;
import com.keyloop.scheduler.exception.ReplayedFailureException;
import com.keyloop.scheduler.exception.RequestInProgressException;
import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.exception.SlotUnavailableException;
import com.keyloop.scheduler.exception.VehicleAlreadyBookedException;
import com.keyloop.scheduler.exception.VehicleNotOwnedException;
import com.keyloop.scheduler.model.AppointmentDetails;
import com.keyloop.scheduler.model.AppointmentStatus;
import com.keyloop.scheduler.model.BookingCommand;
import com.keyloop.scheduler.model.BookingPlan;
import com.keyloop.scheduler.model.BookingResult;
import com.keyloop.scheduler.model.IdempotencyDecision;
import com.keyloop.scheduler.model.WorkingHours;

/**
 * The orchestration: idempotency first, then the retry loop over (bay, technician) pairs. Collaborators are mocked;
 * the "database" errors are built to look like the real ones, and the real thing is in the component tests.
 */
@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    private static final String KEY = "key-1";
    private static final ZoneId SAIGON = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Instant START = Instant.parse("2031-03-03T02:00:00Z");
    private static final BookingCommand COMMAND = new BookingCommand(10, 25, 1, 2, START);
    private static final BookingRules.Timing TIMING = new BookingRules.Timing(START, START.plusSeconds(5400),
            START.plusSeconds(6300), LocalDate.of(2031, 3, 3),
            new WorkingHours(LocalTime.of(8, 0), LocalTime.of(17, 0)), SAIGON);

    @Mock CustomerService customers;
    @Mock IdempotencyService idempotency;
    @Mock BookingPlanner planner;
    @Mock BookingTransaction transaction;
    @Mock AppointmentService appointments;

    private final io.micrometer.core.instrument.simple.SimpleMeterRegistry meters =
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    private BookingService service;
    private final UUID appointmentId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new BookingService(customers, idempotency, planner, transaction, appointments, meters);
    }

    private static AppointmentDetails details(UUID id) {
        return new AppointmentDetails(id, AppointmentStatus.CONFIRMED, 0, 10, "Customer", 25, "VIN", "Make", "Model",
                1, "Dealership", "Asia/Ho_Chi_Minh", 2, "FULL_SERVICE", "Full service", 90, 4, "Bay 2", 7, "Tech",
                START, START.plusSeconds(5400), START);
    }

    private void givenClaimSucceeds() {
        when(idempotency.begin(10, KEY, COMMAND.requestHash())).thenReturn(new IdempotencyDecision.Proceed());
    }

    private void givenPlan(List<Long> bays, List<Long> technicians) {
        when(planner.plan(COMMAND)).thenReturn(new BookingPlan(TIMING, bays, technicians));
    }

    /** Looks like what PostgreSQL raises when an exclusion constraint refuses an insert. */
    private static RuntimeException exclusionViolation(String constraint) {
        return new DataIntegrityViolationException("could not execute statement", new SQLException(
                "conflicting key value violates exclusion constraint \"" + constraint + "\"", "23P01"));
    }

    private static RuntimeException deadlockVictim() {
        return new DataIntegrityViolationException("deadlock", new SQLException("deadlock detected", "40P01"));
    }

    // ------------------------------------------------------------------ the happy path

    @Test
    void theFirstFreeBayAndTheLeastBusyTechnicianAreTriedFirstAndTheResultIsReturned() {
        givenClaimSucceeds();
        givenPlan(List.of(1L, 2L), List.of(11L, 10L));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 11)).thenReturn(appointmentId);
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        BookingResult result = service.book(KEY, COMMAND);

        assertThat(result.replayed()).isFalse();
        assertThat(result.details().id()).isEqualTo(appointmentId);
        verify(idempotency, never()).fail(anyLong(), any(), any(), any());
        verify(idempotency, never()).release(anyLong(), any());
    }

    @Test
    void ownershipIsCheckedBeforeTheKeyIsTouched() {
        doThrow(new VehicleNotOwnedException(25, 10)).when(customers).requireOwnedVehicle(10, 25);

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(VehicleNotOwnedException.class);
        verifyNoInteractions(idempotency, planner, transaction);
    }

    // ------------------------------------------------------------------ idempotency

    @Test
    void aRetryOfASuccessfulBookingReturnsTheSameAppointmentWithoutBookingAgain() {
        when(idempotency.begin(10, KEY, COMMAND.requestHash())).thenReturn(new IdempotencyDecision.ReplaySuccess(appointmentId));
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        BookingResult result = service.book(KEY, COMMAND);

        assertThat(result.replayed()).isTrue();
        assertThat(result.details().id()).isEqualTo(appointmentId);
        verifyNoInteractions(planner, transaction);
    }

    @Test
    void aRetryOfAFailedBookingGetsTheSameFailureAgain() {
        when(idempotency.begin(10, KEY, COMMAND.requestHash()))
                .thenReturn(new IdempotencyDecision.ReplayFailure(ErrorCode.SLOT_UNAVAILABLE, "taken"));

        assertThatThrownBy(() -> service.book(KEY, COMMAND))
                .isInstanceOfSatisfying(ReplayedFailureException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SLOT_UNAVAILABLE);
                    assertThat(e.getMessage()).isEqualTo("taken");
                });
        verifyNoInteractions(planner, transaction);
    }

    @Test
    void aRequestThatIsStillInProgressElsewhereIsRefusedWithoutReleasingSomeoneElsesClaim() {
        when(idempotency.begin(10, KEY, COMMAND.requestHash())).thenThrow(new RequestInProgressException("wait"));

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(RequestInProgressException.class);
        verify(idempotency, never()).release(anyLong(), any());
        verifyNoInteractions(planner, transaction);
    }

    // ------------------------------------------------------------------ the retry loop

    @Test
    void whenTheBayWasJustTakenTheNextBayIsTriedWithTheSameTechnician() {
        givenClaimSucceeds();
        givenPlan(List.of(1L, 2L), List.of(10L, 11L));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 10)).thenThrow(exclusionViolation(BookingConflicts.BAY_CONSTRAINT));
        when(transaction.reserve(COMMAND, KEY, TIMING, 2, 10)).thenReturn(appointmentId);
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        assertThat(service.book(KEY, COMMAND).details().id()).isEqualTo(appointmentId);
    }

    @Test
    void whenTheTechnicianWasJustTakenTheNextTechnicianIsTriedInTheSameBay() {
        givenClaimSucceeds();
        givenPlan(List.of(1L, 2L), List.of(10L, 11L));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 10))
                .thenThrow(exclusionViolation(BookingConflicts.TECHNICIAN_CONSTRAINT));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 11)).thenReturn(appointmentId);
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        assertThat(service.book(KEY, COMMAND).details().id()).isEqualTo(appointmentId);
    }

    @Test
    void bothResourcesLosingTheRaceMovesBothToTheNextCandidates() {
        givenClaimSucceeds();
        givenPlan(List.of(1L, 2L), List.of(10L, 11L));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 10)).thenThrow(exclusionViolation(BookingConflicts.BAY_CONSTRAINT));
        when(transaction.reserve(COMMAND, KEY, TIMING, 2, 10))
                .thenThrow(exclusionViolation(BookingConflicts.TECHNICIAN_CONSTRAINT));
        when(transaction.reserve(COMMAND, KEY, TIMING, 2, 11)).thenReturn(appointmentId);
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        assertThat(service.book(KEY, COMMAND).details().id()).isEqualTo(appointmentId);
    }

    @Test
    void aDeadlockVictimIsRetriedWithTheSamePairBecauseNothingWasWritten() {
        givenClaimSucceeds();
        givenPlan(List.of(1L), List.of(10L));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 10)).thenThrow(deadlockVictim()).thenReturn(appointmentId);
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        assertThat(service.book(KEY, COMMAND).details().id()).isEqualTo(appointmentId);
        verify(transaction, times(2)).reserve(COMMAND, KEY, TIMING, 1, 10);
    }

    @Test
    void whenEveryBayIsTakenTheBookingFailsAsSlotUnavailableAndTheFailureIsRemembered() {
        givenClaimSucceeds();
        givenPlan(List.of(1L, 2L), List.of(10L));
        when(transaction.reserve(eq(COMMAND), eq(KEY), eq(TIMING), anyLong(), anyLong()))
                .thenThrow(exclusionViolation(BookingConflicts.BAY_CONSTRAINT));

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(SlotUnavailableException.class);

        verify(idempotency).fail(eq(10L), eq(KEY), eq(ErrorCode.SLOT_UNAVAILABLE), any());
        verify(idempotency, never()).release(anyLong(), any());
    }

    @Test
    void aVehicleConflictStopsAtOnceBecauseNoOtherBayOrTechnicianCanHelp() {
        givenClaimSucceeds();
        givenPlan(List.of(1L, 2L, 3L), List.of(10L, 11L));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 10)).thenThrow(exclusionViolation(BookingConflicts.VEHICLE_CONSTRAINT));

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(VehicleAlreadyBookedException.class);

        verify(transaction, times(1)).reserve(any(), any(), any(), anyLong(), anyLong());
        verify(idempotency).fail(eq(10L), eq(KEY), eq(ErrorCode.VEHICLE_ALREADY_BOOKED), any());
    }

    @Test
    void deadlocksThatNeverEndGiveUpAfterABoundedNumberOfAttempts() {
        givenClaimSucceeds();
        givenPlan(List.of(1L, 2L), List.of(10L, 11L));
        when(transaction.reserve(eq(COMMAND), eq(KEY), eq(TIMING), anyLong(), anyLong())).thenThrow(deadlockVictim());

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(SlotUnavailableException.class);

        // 2 bays + 2 technicians + 3 transient retries
        verify(transaction, times(7)).reserve(eq(COMMAND), eq(KEY), eq(TIMING), anyLong(), anyLong());
    }

    // ------------------------------------------------------------------ failures of the planning step

    @Test
    void noFreeSlotFoundWhilePlanningIsAStoredFailure() {
        givenClaimSucceeds();
        when(planner.plan(COMMAND)).thenThrow(new SlotUnavailableException("none free"));

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(SlotUnavailableException.class);

        verify(idempotency).fail(10, KEY, ErrorCode.SLOT_UNAVAILABLE, "none free");
        verifyNoInteractions(transaction);
    }

    @Test
    void aVehicleAlreadyBookedFoundWhilePlanningIsAStoredFailure() {
        givenClaimSucceeds();
        when(planner.plan(COMMAND)).thenThrow(new VehicleAlreadyBookedException("busy"));

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(VehicleAlreadyBookedException.class);

        verify(idempotency).fail(10, KEY, ErrorCode.VEHICLE_ALREADY_BOOKED, "busy");
    }

    @Test
    void aValidationErrorIsNotStoredAndTheKeyIsGivenBackSoTheClientCanFixTheRequestAndRetry() {
        givenClaimSucceeds();
        when(planner.plan(COMMAND)).thenThrow(new InvalidBookingRequestException("closed on Sunday"));

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(InvalidBookingRequestException.class);

        InOrder order = inOrder(idempotency);
        order.verify(idempotency).begin(10, KEY, COMMAND.requestHash());
        order.verify(idempotency).release(10, KEY);
        verify(idempotency, never()).fail(anyLong(), any(), any(), any());
    }

    @Test
    void aMissingResourceIsNotStoredEither() {
        givenClaimSucceeds();
        when(planner.plan(COMMAND)).thenThrow(new ResourceNotFoundException("Dealership", 1));

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(ResourceNotFoundException.class);

        verify(idempotency).release(10, KEY);
    }

    @Test
    void anUnexpectedDatabaseErrorIsNotSwallowedAsAConflictAndReleasesTheKey() {
        givenClaimSucceeds();
        givenPlan(List.of(1L), List.of(10L));
        RuntimeException foreignKeyViolation = new DataIntegrityViolationException("fk",
                new SQLException("violates foreign key constraint \"fk_appointment_bay_dealership\"", "23503"));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 10)).thenThrow(foreignKeyViolation);

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isSameAs(foreignKeyViolation);

        verify(idempotency).release(10, KEY);
        verify(idempotency, never()).fail(anyLong(), any(), any(), any());
    }

    @Test
    void aFailureWhileReleasingTheKeyDoesNotHideTheOriginalError() {
        givenClaimSucceeds();
        RuntimeException original = new InvalidBookingRequestException("bad");
        when(planner.plan(COMMAND)).thenThrow(original);
        doThrow(new IllegalStateException("db down")).when(idempotency).release(10, KEY);

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isSameAs(original)
                .satisfies(e -> assertThat(e.getSuppressed()).hasSize(1));
    }

    // ------------------------------------------------------------------ metrics

    private double bookings(String outcome) {
        var counter = meters.find("scheduler.bookings").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private double conflicts(String kind) {
        var counter = meters.find("scheduler.booking.conflicts").tag("kind", kind).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void aSuccessfulBookingIsCountedAndTimedAsCreated() {
        givenClaimSucceeds();
        givenPlan(List.of(1L), List.of(10L));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 10)).thenReturn(appointmentId);
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        service.book(KEY, COMMAND);

        assertThat(bookings("created")).isEqualTo(1);
        assertThat(meters.find("scheduler.booking.duration").tag("outcome", "created").timer().count()).isEqualTo(1);
    }

    @Test
    void aReplayedSuccessAndAReplayedFailureAreBothCountedAsReplayed() {
        when(idempotency.begin(10, KEY, COMMAND.requestHash())).thenReturn(new IdempotencyDecision.ReplaySuccess(appointmentId))
                .thenReturn(new IdempotencyDecision.ReplayFailure(ErrorCode.SLOT_UNAVAILABLE, "taken"));
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        service.book(KEY, COMMAND);
        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(ReplayedFailureException.class);

        assertThat(bookings("replayed")).isEqualTo(2);
        assertThat(bookings("slot_unavailable")).as("a replay is not a new conflict").isZero();
    }

    @Test
    void everyKnownFailureIsCountedUnderItsErrorCode() {
        givenClaimSucceeds();
        when(planner.plan(COMMAND)).thenThrow(new SlotUnavailableException("none free"))
                .thenThrow(new InvalidBookingRequestException("closed"))
                .thenThrow(new ResourceNotFoundException("Dealership", 1));

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(RuntimeException.class);
        }

        assertThat(bookings("slot_unavailable")).isEqualTo(1);
        assertThat(bookings("invalid_booking_request")).isEqualTo(1);
        assertThat(bookings("resource_not_found")).isEqualTo(1);
    }

    @Test
    void anUnexpectedErrorIsCountedAsErrorAndStillThrown() {
        givenClaimSucceeds();
        when(planner.plan(COMMAND)).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> service.book(KEY, COMMAND)).isInstanceOf(IllegalStateException.class);

        assertThat(bookings("error")).isEqualTo(1);
    }

    @Test
    void everyLostAttemptIsCountedByTheKindOfConflict() {
        givenClaimSucceeds();
        givenPlan(List.of(1L, 2L), List.of(10L, 11L));
        when(transaction.reserve(COMMAND, KEY, TIMING, 1, 10)).thenThrow(exclusionViolation(BookingConflicts.BAY_CONSTRAINT));
        when(transaction.reserve(COMMAND, KEY, TIMING, 2, 10)).thenThrow(deadlockVictim()).thenReturn(appointmentId);
        when(appointments.getDetails(appointmentId)).thenReturn(details(appointmentId));

        service.book(KEY, COMMAND);

        assertThat(conflicts("bay")).isEqualTo(1);
        assertThat(conflicts("transient")).isEqualTo(1);
        assertThat(conflicts("technician")).isZero();
    }
}
