package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;

import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.LockAcquisitionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

import com.keyloop.scheduler.service.BookingConflicts.Kind;

/** What each database error means for a booking attempt. */
class BookingConflictsTest {

    @Test
    void anExclusionViolationNamesTheResourceThatWasTaken() {
        assertThat(BookingConflicts.classify("23P01", "ex_appointment_bay_no_overlap")).isEqualTo(Kind.BAY);
        assertThat(BookingConflicts.classify("23P01", "ex_appointment_technician_no_overlap")).isEqualTo(Kind.TECHNICIAN);
        assertThat(BookingConflicts.classify("23P01", "ex_appointment_vehicle_no_overlap")).isEqualTo(Kind.VEHICLE);
    }

    @Test
    void aDeadlockOrSerializationVictimIsTransient() {
        assertThat(BookingConflicts.classify("40P01", null)).isEqualTo(Kind.TRANSIENT);
        assertThat(BookingConflicts.classify("40001", null)).isEqualTo(Kind.TRANSIENT);
    }

    @Test
    void anyOtherErrorIsNotAConflictAndMustNotBeSwallowed() {
        assertThat(BookingConflicts.classify("23503", "fk_appointment_bay_dealership")).isEqualTo(Kind.NONE);   // FK
        assertThat(BookingConflicts.classify("23505", "something_unique")).isEqualTo(Kind.NONE);
        assertThat(BookingConflicts.classify("23P01", "some_other_exclusion")).isEqualTo(Kind.NONE);
        assertThat(BookingConflicts.classify("23P01", null)).isEqualTo(Kind.NONE);
        assertThat(BookingConflicts.classify(null, null)).isEqualTo(Kind.NONE);
    }

    // ------------------------------------------------------------------ finding the error inside wrappers

    @Test
    void aHibernateConstraintViolationWrappedBySpringIsRecognised() {
        var sql = new SQLException("conflicting key value violates exclusion constraint \"ex_appointment_bay_no_overlap\"",
                "23P01");
        var hibernate = new ConstraintViolationException("could not execute statement", sql,
                "ex_appointment_bay_no_overlap");

        assertThat(BookingConflicts.classify(new DataIntegrityViolationException("x", hibernate))).isEqualTo(Kind.BAY);
    }

    @Test
    void theConstraintNameIsReadFromTheMessageWhenHibernateDoesNotProvideIt() {
        var sql = new SQLException("conflicting key value violates exclusion constraint \"ex_appointment_vehicle_no_overlap\"",
                "23P01");
        var hibernate = new ConstraintViolationException("could not execute statement", sql, null);

        assertThat(BookingConflicts.classify(new DataIntegrityViolationException("x", hibernate))).isEqualTo(Kind.VEHICLE);
    }

    @Test
    void aDeadlockVictimIsRecognisedThroughSpringAndHibernateWrappers() {
        var sql = new SQLException("deadlock detected", "40P01");
        var hibernate = new LockAcquisitionException("could not execute statement", sql);

        assertThat(BookingConflicts.classify(new CannotAcquireLockException("x", hibernate))).isEqualTo(Kind.TRANSIENT);
    }

    @Test
    void aPlainSqlExceptionIsClassifiedByItsState() {
        assertThat(BookingConflicts.classify(new RuntimeException("wrapper", new SQLException("deadlock", "40P01"))))
                .isEqualTo(Kind.TRANSIENT);
    }

    @Test
    void anErrorWithoutAnySqlCauseIsNotAConflict() {
        assertThat(BookingConflicts.classify(new IllegalStateException("boom"))).isEqualTo(Kind.NONE);
        assertThat(BookingConflicts.classify(new RuntimeException("outer", new IllegalArgumentException("inner"))))
                .isEqualTo(Kind.NONE);
    }
}
