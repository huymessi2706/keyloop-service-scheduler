package com.keyloop.scheduler.controller;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.keyloop.scheduler.TestcontainersConfiguration;

/**
 * Component test: the real application (controller, service, repositories, Flyway schema, seed data) against a
 * real PostgreSQL started by Testcontainers. Only the clock is replaced so "today" is deterministic.
 *
 * <p>Seed data (V2__seed.sql): Saigon is open Mon-Sat 08:00-17:00 (UTC+7) with 3 general bays and 3 technicians
 * qualified for FULL_SERVICE (90 min + 15 min buffer). Mumbai is open Mon-Fri 09:00-18:00 (UTC+5:30).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, AvailabilityApiIT.TestClockConfig.class})
class AvailabilityApiIT {

    /** Saturday 2031-03-01 00:00 UTC, so Monday 2031-03-03 and Tuesday 2031-03-04 are in the future. */
    private static final Instant NOW = Instant.parse("2031-03-01T00:00:00Z");
    private static final ZoneId SAIGON = ZoneId.of("Asia/Ho_Chi_Minh");

    @TestConfiguration
    static class TestClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOW);
        }
    }

    /** A clock the test can move; {@code withZone} returns a snapshot, which is all the service needs. */
    static final class MutableClock extends Clock {
        private volatile Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant) {
            this(instant, ZoneOffset.UTC);
        }

        private MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void set(Instant instant) {
            this.instant = instant;
        }

        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId z) { return new MutableClock(instant, z); }
        @Override public Instant instant() { return instant; }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired MutableClock clock;

    @BeforeEach
    void reset() {
        clock.set(NOW);
        jdbc.sql("DELETE FROM appointment").update();
    }

    @AfterEach
    void removeTestCatalogue() {
        jdbc.sql("DELETE FROM technician_qualification WHERE service_type_id IN "
                + "(SELECT id FROM service_type WHERE code = 'PAINT_JOB')").update();
        jdbc.sql("DELETE FROM service_type WHERE code = 'PAINT_JOB'").update();
        jdbc.sql("DELETE FROM bay_type WHERE code = 'PAINT'").update();
    }

    // ------------------------------------------------------------------ helpers

    private ResultActions availability(long dealership, String serviceCode, String date, String extra)
            throws Exception {
        long serviceId = jdbc.sql("SELECT id FROM service_type WHERE code = :c").param("c", serviceCode)
                .query(Long.class).single();
        return mvc.perform(get("/api/v1/availability?dealershipId=" + dealership + "&serviceTypeId=" + serviceId
                + "&date=" + date + extra));
    }

    private long dealershipId(String name) {
        return jdbc.sql("SELECT id FROM dealership WHERE name = :n").param("n", name).query(Long.class).single();
    }

    private long vehicleId(String vin) {
        return jdbc.sql("SELECT id FROM vehicle WHERE vin = :v").param("v", vin).query(Long.class).single();
    }

    /** Inserts a confirmed FULL_SERVICE appointment at a Saigon bay/technician/vehicle, starting at the instant. */
    private void bookSaigon(String bay, String technician, String vin, String startLocal) {
        OffsetDateTime start = OffsetDateTime.parse(startLocal);
        jdbc.sql("""
                INSERT INTO appointment (customer_id, vehicle_id, dealership_id, service_type_id, service_bay_id,
                                         technician_id, start_at, end_at, bay_release_at)
                SELECT v.customer_id, v.id, d.id, st.id, b.id, t.id, :start,
                       :start + st.duration_minutes * interval '1 minute',
                       :start + (st.duration_minutes + st.buffer_minutes) * interval '1 minute'
                FROM vehicle v, dealership d, service_type st, service_bay b, technician t
                WHERE v.vin = :vin AND d.name = 'Keyloop Saigon Motors' AND st.code = 'FULL_SERVICE'
                  AND b.dealership_id = d.id AND b.name = :bay AND t.dealership_id = d.id AND t.full_name = :tech""")
                .param("start", start).param("vin", vin).param("bay", bay).param("tech", technician).update();
    }

    private static final String HONDA = "1HGCM82633A004352";
    private static final String PRIUS = "JTDKB20U793012345";
    private static final String GOLF = "WVWZZZ1JZXW000001";

    // ------------------------------------------------------------------ the happy paths

    @Test
    void anEmptyDayOffersEveryStartThatFitsInsideOpeningHours() throws Exception {
        availability(dealershipId("Keyloop Saigon Motors"), "FULL_SERVICE", "2031-03-03", "")
                .andExpect(status().isOk())
                .andExpect(header().string("X-Correlation-Id", org.hamcrest.Matchers.notNullValue()))
                .andExpect(jsonPath("$.data.timeZone").value("Asia/Ho_Chi_Minh"))
                .andExpect(jsonPath("$.data.durationMinutes").value(90))
                .andExpect(jsonPath("$.data.bufferMinutes").value(15))
                .andExpect(jsonPath("$.data.slots.length()").value(30))
                .andExpect(jsonPath("$.data.slots[0].startAt").value("2031-03-03T08:00:00+07:00"))
                .andExpect(jsonPath("$.data.slots[0].endAt").value("2031-03-03T09:30:00+07:00"))
                .andExpect(jsonPath("$.data.slots[29].startAt").value("2031-03-03T15:15:00+07:00"));
    }

    @Test
    void aClosedWeekdayReturnsAnEmptyListNotAnError() throws Exception {
        availability(dealershipId("Keyloop Saigon Motors"), "FULL_SERVICE", "2031-03-02", "")    // a Sunday
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slots").isEmpty());
    }

    @Test
    void theOtherDealershipUsesItsOwnHoursAndATimeZoneWithAHalfHourOffset() throws Exception {
        availability(dealershipId("Keyloop Mumbai Motors"), "FULL_SERVICE", "2031-03-04", "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.timeZone").value("Asia/Kolkata"))
                .andExpect(jsonPath("$.data.slots[0].startAt").value("2031-03-04T09:00:00+05:30"))
                .andExpect(jsonPath("$.data.slots.length()").value(30));
    }

    // ------------------------------------------------------------------ existing appointments

    @Test
    void oneOrTwoBookedBaysLeaveTheDayUnchangedBecauseAnotherBayIsFree() throws Exception {
        bookSaigon("Bay 1", "Tran Van An", HONDA, "2031-03-03T09:00:00+07:00");
        bookSaigon("Bay 2", "Le Thi Binh", PRIUS, "2031-03-03T09:00:00+07:00");

        availability(dealershipId("Keyloop Saigon Motors"), "FULL_SERVICE", "2031-03-03", "")
                .andExpect(jsonPath("$.data.slots.length()").value(30));
    }

    @Test
    void whenEveryBayAndTechnicianIsTakenTheNextStartIsAfterTheBayBufferEnds() throws Exception {
        bookSaigon("Bay 1", "Tran Van An", HONDA, "2031-03-03T09:00:00+07:00");
        bookSaigon("Bay 2", "Le Thi Binh", PRIUS, "2031-03-03T09:00:00+07:00");
        bookSaigon("Bay 3", "Pham Van Cuong", GOLF, "2031-03-03T09:00:00+07:00");

        // work ends 10:30 but the bays are held until 10:45 (15 minute buffer)
        availability(dealershipId("Keyloop Saigon Motors"), "FULL_SERVICE", "2031-03-03", "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slots[0].startAt").value("2031-03-03T10:45:00+07:00"))
                .andExpect(jsonPath("$.data.slots.length()").value(19));
    }

    @Test
    void aCancelledAppointmentNoLongerOccupiesAnything() throws Exception {
        bookSaigon("Bay 1", "Tran Van An", HONDA, "2031-03-03T09:00:00+07:00");
        bookSaigon("Bay 2", "Le Thi Binh", PRIUS, "2031-03-03T09:00:00+07:00");
        bookSaigon("Bay 3", "Pham Van Cuong", GOLF, "2031-03-03T09:00:00+07:00");
        jdbc.sql("UPDATE appointment SET status = 'CANCELLED'").update();

        availability(dealershipId("Keyloop Saigon Motors"), "FULL_SERVICE", "2031-03-03", "")
                .andExpect(jsonPath("$.data.slots.length()").value(30))
                .andExpect(jsonPath("$.data.slots[0].startAt").value("2031-03-03T08:00:00+07:00"));
    }

    @Test
    void theVehicleFilterRemovesStartsWhereThatVehicleIsAlreadyBooked() throws Exception {
        bookSaigon("Bay 1", "Tran Van An", HONDA, "2031-03-03T09:00:00+07:00");
        long saigon = dealershipId("Keyloop Saigon Motors");

        availability(saigon, "FULL_SERVICE", "2031-03-03", "&vehicleId=" + vehicleId(HONDA))
                .andExpect(jsonPath("$.data.slots[0].startAt").value("2031-03-03T10:30:00+07:00"))
                .andExpect(jsonPath("$.data.slots.length()").value(20));
        availability(saigon, "FULL_SERVICE", "2031-03-03", "&vehicleId=" + vehicleId(GOLF))
                .andExpect(jsonPath("$.data.slots.length()").value(30));
    }

    // ------------------------------------------------------------------ "today"

    @Test
    void onTheDayItselfStartsThatAreAlreadyPastAreNotOffered() throws Exception {
        clock.set(Instant.parse("2031-03-03T03:00:00Z"));                     // 10:00 in Saigon

        availability(dealershipId("Keyloop Saigon Motors"), "FULL_SERVICE", "2031-03-03", "")
                .andExpect(jsonPath("$.data.slots[0].startAt").value("2031-03-03T10:15:00+07:00"));
    }

    // ------------------------------------------------------------------ errors

    @Test
    void anUnknownDealershipIs404() throws Exception {
        availability(999, "FULL_SERVICE", "2031-03-03", "")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.error.detail").value("Dealership 999 was not found"));
    }

    @Test
    void anUnknownServiceTypeIs404() throws Exception {
        mvc.perform(get("/api/v1/availability?dealershipId=" + dealershipId("Keyloop Saigon Motors")
                        + "&serviceTypeId=9999&date=2031-03-03"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.detail").value("Service type 9999 was not found"));
    }

    @Test
    void anUnknownVehicleIs404() throws Exception {
        availability(dealershipId("Keyloop Saigon Motors"), "FULL_SERVICE", "2031-03-03", "&vehicleId=99999")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.detail").value("Vehicle 99999 was not found"));
    }

    @Test
    void aDateInThePastIs422() throws Exception {
        availability(dealershipId("Keyloop Saigon Motors"), "FULL_SERVICE", "2031-02-28", "")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("INVALID_BOOKING_REQUEST"));
    }

    @Test
    void theLastDayOfTheBookingWindowIsAllowedAndTheNextIsNot() throws Exception {
        long saigon = dealershipId("Keyloop Saigon Motors");

        availability(saigon, "FULL_SERVICE", "2031-05-30", "").andExpect(status().isOk());          // today + 90
        availability(saigon, "FULL_SERVICE", "2031-05-31", "").andExpect(status().isUnprocessableEntity());
    }

    @Test
    void aServiceNeedingABayTypeTheDealershipDoesNotHaveIs422() throws Exception {
        jdbc.sql("INSERT INTO bay_type (code, name) VALUES ('PAINT', 'Paint booth')").update();
        jdbc.sql("""
                INSERT INTO service_type (code, name, duration_minutes, buffer_minutes, required_bay_type_id)
                SELECT 'PAINT_JOB', 'Paint job', 240, 30, id FROM bay_type WHERE code = 'PAINT'""").update();

        availability(dealershipId("Keyloop Saigon Motors"), "PAINT_JOB", "2031-03-03", "")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("SERVICE_NOT_AVAILABLE_AT_DEALERSHIP"))
                .andExpect(jsonPath("$.error.detail").value(org.hamcrest.Matchers.containsString("no active bay")));
    }

    @Test
    void aBadlyFormedRequestIs400WithTheOffendingParameterNamed() throws Exception {
        mvc.perform(get("/api/v1/availability?dealershipId=1&serviceTypeId=2&date=tomorrow"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("date")));
    }

    @Test
    void aClientCorrelationIdIsEchoedEndToEnd() throws Exception {
        mvc.perform(get("/api/v1/availability?dealershipId=999&serviceTypeId=1&date=2031-03-03")
                        .header("X-Correlation-Id", "it-trace-42"))
                .andExpect(header().string("X-Correlation-Id", "it-trace-42"))
                .andExpect(jsonPath("$.meta.correlationId").value("it-trace-42"));
    }
}
