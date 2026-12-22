package com.keyloop.scheduler.service;

import java.sql.SQLException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.hibernate.JDBCException;
import org.hibernate.exception.ConstraintViolationException;

/**
 * Tells what a database error means for a booking attempt. PostgreSQL is the final arbiter of "no double
 * booking" (exclusion constraints, docs/03), so a failed insert is not a bug but an answer.
 *
 * <p>The two kinds of "someone got there first" look different: a clean exclusion violation ({@code 23P01}), or a
 * deadlock victim ({@code 40P01}), which happens when several concurrent inserts wait on each other's
 * constraint checks. Both leave nothing written.
 */
final class BookingConflicts {

    enum Kind {
        /** That bay was just taken: try another bay. */
        BAY,
        /** That technician was just taken: try another technician. */
        TECHNICIAN,
        /** The vehicle is already booked then: no retry can help. */
        VEHICLE,
        /** Aborted as a deadlock or serialization victim: nothing was written, retry the same attempt. */
        TRANSIENT,
        /** Not a booking conflict: a real error that must not be swallowed. */
        NONE
    }

    static final String BAY_CONSTRAINT = "ex_appointment_bay_no_overlap";
    static final String TECHNICIAN_CONSTRAINT = "ex_appointment_technician_no_overlap";
    static final String VEHICLE_CONSTRAINT = "ex_appointment_vehicle_no_overlap";

    private BookingConflicts() {
    }

    static Kind classify(String sqlState, String constraint) {
        if ("23P01".equals(sqlState)) {                        // exclusion_violation
            if (BAY_CONSTRAINT.equals(constraint)) {
                return Kind.BAY;
            }
            if (TECHNICIAN_CONSTRAINT.equals(constraint)) {
                return Kind.TECHNICIAN;
            }
            if (VEHICLE_CONSTRAINT.equals(constraint)) {
                return Kind.VEHICLE;
            }
            return Kind.NONE;
        }
        if ("40P01".equals(sqlState) || "40001".equals(sqlState)) {   // deadlock_detected, serialization_failure
            return Kind.TRANSIENT;
        }
        return Kind.NONE;
    }

    /** The PostgreSQL message names the constraint: {@code ... violates exclusion constraint "ex_..."}. */
    private static final Pattern CONSTRAINT_IN_MESSAGE = Pattern.compile("constraint \"([^\"]+)\"");

    /**
     * Finds the database error inside whatever Spring and Hibernate wrapped it in. Only Hibernate's own exception
     * types and {@code SQLException} are used, so the service layer does not depend on the JDBC driver.
     */
    static Kind classify(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException violation) {
                String constraint = violation.getConstraintName() != null ? violation.getConstraintName()
                        : constraintFromMessage(violation);
                return classify(violation.getSQLState(), constraint);
            }
            if (t instanceof JDBCException jdbc) {                 // for example a deadlock victim (40P01)
                return classify(jdbc.getSQLState(), constraintFromMessage(jdbc));
            }
            if (t instanceof SQLException sql) {
                return classify(sql.getSQLState(), constraintFromMessage(sql));
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return Kind.NONE;
    }

    private static String constraintFromMessage(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c.getMessage() != null) {
                Matcher m = CONSTRAINT_IN_MESSAGE.matcher(c.getMessage());
                if (m.find()) {
                    return m.group(1);
                }
            }
        }
        return null;
    }
}
