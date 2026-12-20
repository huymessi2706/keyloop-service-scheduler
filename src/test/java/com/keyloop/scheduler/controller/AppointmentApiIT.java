package com.keyloop.scheduler.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.support.Db;
import com.keyloop.scheduler.support.TestClockConfig;

/**
 * POST /api/v1/appointments end to end: HTTP in, real PostgreSQL underneath, seed data from V2__seed.sql.
 * Saigon opens Monday to Saturday 08:00 to 17:00 (+07:00) with 3 general bays and 3 technicians qualified for
 * FULL_SERVICE (90 minutes of work plus 15 minutes of bay buffer).
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics            // Spring Boot switches metrics export off in tests unless asked
@Import({TestcontainersConfiguration.class, TestClockConfig.class})
class AppointmentApiIT {

    private static final String HONDA = "1HGCM82633A004352";     // Nguyen Van A
    private static final String PRIUS = "JTDKB20U793012345";     // Nguyen Van A
    private static final String GOLF = "WVWZZZ1JZXW000001";      // Tran Thi B
    private static final String TESLA = "5YJSA1E26HF000001";     // Anil Kumar

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired TestClockConfig.MutableClock clock;

    private Db db;
    private long saigon;
    private long fullService;

    @BeforeEach
    void setUp() {
        db = new Db(jdbc);
        db.clean();
        clock.set(TestClockConfig.START);
        saigon = db.dealership("Keyloop Saigon Motors");
        fullService = db.serviceType("FULL_SERVICE");
    }

    // ------------------------------------------------------------------ helpers

    private ResultActions book(String key, String vin, String startAt) throws Exception {
        long vehicle = db.vehicle(vin);
        return book(key, db.customerOfVehicle(vehicle), vehicle, saigon, fullService, startAt);
    }

    private ResultActions book(String key, long customer, long vehicle, long dealership, long service, String startAt)
            throws Exception {
        String body = String.format("{\"customerId\":%d,\"vehicleId\":%d,\"dealershipId\":%d,\"serviceTypeId\":%d,"
                + "\"startAt\":\"%s\"}", customer, vehicle, dealership, service, startAt);
        return mvc.perform(post("/api/v1/appointments").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String monday(String time) {
        return "2031-03-03T" + time + ":00+07:00";
    }

    private void bookThreeBaysAtNine() throws Exception {
        book("fill-1", HONDA, monday("09:00")).andExpect(status().isCreated());
        book("fill-2", PRIUS, monday("09:00")).andExpect(status().isCreated());     // same owner, different vehicle
        book("fill-3", GOLF, monday("09:00")).andExpect(status().isCreated());
    }

    // ------------------------------------------------------------------ success

    @Test
    void aBookingIs201AndRecordsTheAppointmentWithItsBayAndTechnician() throws Exception {
        book("key-1", HONDA, monday("09:00"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", startsWith("/api/v1/appointments/")))
                .andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.customer.fullName").value("Nguyen Van A"))
                .andExpect(jsonPath("$.data.vehicle.vin").value(HONDA))
                .andExpect(jsonPath("$.data.dealership.name").value("Keyloop Saigon Motors"))
                .andExpect(jsonPath("$.data.serviceType.code").value("FULL_SERVICE"))
                .andExpect(jsonPath("$.data.serviceBay.name").value(org.hamcrest.Matchers.startsWith("Bay ")))
                .andExpect(jsonPath("$.data.technician.fullName").exists())
                .andExpect(jsonPath("$.data.startAt").value(monday("09:00")))
                .andExpect(jsonPath("$.data.endAt").value(monday("10:30")))
                .andExpect(jsonPath("$.data.version").value(0));

        assertThat(db.count("SELECT count(*) FROM appointment WHERE status = 'CONFIRMED'")).isEqualTo(1);
        // the bay is held 15 minutes longer than the work (the buffer)
        assertThat(db.count("SELECT EXTRACT(EPOCH FROM (bay_release_at - end_at))::bigint FROM appointment")).isEqualTo(900);
        assertThat(db.count("SELECT count(*) FROM idempotency_key WHERE status = 'COMPLETED' AND appointment_id IS NOT NULL"))
                .isEqualTo(1);
    }

    @Test
    void theLocationPointsAtTheNewAppointmentId() throws Exception {
        String location = book("key-1", HONDA, monday("09:00")).andReturn().getResponse().getHeader("Location");

        UUID inDatabase = jdbc.sql("SELECT id FROM appointment").query(UUID.class).single();
        assertThat(location).isEqualTo("/api/v1/appointments/" + inDatabase);
    }

    @Test
    void aStartWrittenInUtcIsTheSameMomentAsOneWrittenInTheDealershipsOffset() throws Exception {
        book("key-1", HONDA, "2031-03-03T02:00:00Z")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.startAt").value(monday("09:00")));
    }

    @Test
    void theBookedTimeDisappearsFromThatVehiclesAvailability() throws Exception {
        long vehicle = db.vehicle(HONDA);
        String url = "/api/v1/availability?dealershipId=" + saigon + "&serviceTypeId=" + fullService
                + "&date=2031-03-03&vehicleId=" + vehicle;
        mvc.perform(get(url)).andExpect(jsonPath("$.data.slots[*].startAt").value(hasItem(monday("09:00"))));

        book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated());

        mvc.perform(get(url))
                .andExpect(jsonPath("$.data.slots[*].startAt").value(not(hasItem(monday("09:00")))))
                .andExpect(jsonPath("$.data.slots[*].startAt").value(not(hasItem(monday("10:15")))))
                .andExpect(jsonPath("$.data.slots[*].startAt").value(hasItem(monday("10:30"))));   // free again when work ends
    }

    // ------------------------------------------------------------------ reading it back (GET /appointments/{id})

    @Test
    void theLocationOfABookingLeadsToTheSameAppointment() throws Exception {
        var created = book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated()).andReturn().getResponse();
        String createdBody = created.getContentAsString();

        mvc.perform(get(created.getHeader("Location")))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.data.id").value((String) com.jayway.jsonpath.JsonPath.read(createdBody, "$.data.id")))
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.vehicle.vin").value(HONDA))
                .andExpect(jsonPath("$.data.serviceBay.name").value(
                        (String) com.jayway.jsonpath.JsonPath.read(createdBody, "$.data.serviceBay.name")))
                .andExpect(jsonPath("$.data.startAt").value(monday("09:00")))
                .andExpect(jsonPath("$.data.endAt").value(monday("10:30")));
    }

    @Test
    void aCancelledAppointmentCanStillBeReadAndShowsItsStatusAndVersion() throws Exception {
        book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated());
        UUID id = jdbc.sql("SELECT id FROM appointment").query(UUID.class).single();
        jdbc.sql("UPDATE appointment SET status = 'CANCELLED', version = 3").update();

        mvc.perform(get("/api/v1/appointments/" + id))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"3\""))
                .andExpect(jsonPath("$.data.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.version").value(3));
    }

    @Test
    void anUnknownAppointmentIs404AndAMalformedIdIs400() throws Exception {
        mvc.perform(get("/api/v1/appointments/" + UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/appointments/123"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"));
    }

    // ------------------------------------------------------------------ assignment policy

    @Test
    void theTechnicianWithTheLeastWorkThatDayIsChosenAndTheBayWithTheLowestId() throws Exception {
        long an = db.technician("Tran Van An");
        // An already has a 90 minute appointment earlier that day, so he is not the least busy
        db.insertAppointment(saigon, db.vehicle(GOLF), db.bay(saigon, "Bay 3"), an, "FULL_SERVICE",
                monday("08:00"), "CONFIRMED");

        book("key-1", HONDA, monday("11:00"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.technician.id").value(not(an)));

        long chosenBay = jdbc.sql("SELECT service_bay_id FROM appointment WHERE vehicle_id = ?").params(db.vehicle(HONDA))
                .query(Long.class).single();
        long lowestGeneralBay = db.id("""
                SELECT min(id) FROM service_bay WHERE dealership_id = ?
                  AND bay_type_id = (SELECT required_bay_type_id FROM service_type WHERE code = 'FULL_SERVICE')""", saigon);
        assertThat(chosenBay).isEqualTo(lowestGeneralBay);
    }

    // ------------------------------------------------------------------ idempotency

    @Test
    void repeatingTheSameRequestReturnsTheSameAppointmentAndBooksNothingNew() throws Exception {
        String first = book("key-1", HONDA, monday("09:00")).andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(first, "$.data.id");

        book("key-1", HONDA, monday("09:00"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.data.id").value(id));

        assertThat(db.count("SELECT count(*) FROM appointment")).isEqualTo(1);
    }

    @Test
    void theSameKeyForADifferentRequestIs422AndBooksNothingNew() throws Exception {
        book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated());

        book("key-1", HONDA, monday("13:00"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));

        assertThat(db.count("SELECT count(*) FROM appointment")).isEqualTo(1);
    }

    @Test
    void theSameKeyMayBeRetriedAfterAValidationErrorOnceTheRequestIsCorrected() throws Exception {
        book("key-1", HONDA, "2031-03-02T09:00:00+07:00")                           // a Sunday: closed
                .andExpect(status().isUnprocessableEntity());

        // the key was given back, so the same key works for the corrected request
        book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated());
    }

    @Test
    void aKeyIsRememberedPerCustomer() throws Exception {
        book("shared", HONDA, monday("09:00")).andExpect(status().isCreated());
        book("shared", GOLF, monday("09:00")).andExpect(status().isCreated());       // another customer, same string

        assertThat(db.count("SELECT count(*) FROM appointment")).isEqualTo(2);
    }

    // ------------------------------------------------------------------ 409: nothing free

    @Test
    void whenEveryBayIsTakenTheNextBookingIs409SlotUnavailableAndTheFailureIsReplayedOnRetry() throws Exception {
        bookThreeBaysAtNine();

        book("late", TESLA, monday("09:00"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SLOT_UNAVAILABLE"));

        // free a bay, then retry with the SAME key: the original answer is repeated, not recomputed
        jdbc.sql("UPDATE appointment SET status = 'CANCELLED' WHERE vehicle_id = ?").params(db.vehicle(HONDA)).update();
        book("late", TESLA, monday("09:00"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SLOT_UNAVAILABLE"));
        assertThat(db.count("SELECT count(*) FROM idempotency_key WHERE failure_code = 'SLOT_UNAVAILABLE'")).isEqualTo(1);

        // a fresh key sees the freed bay
        book("late-again", TESLA, monday("09:00")).andExpect(status().isCreated());
    }

    @Test
    void theBayBufferBlocksTheNextBookingUntilItEnds() throws Exception {
        bookThreeBaysAtNine();                                            // bays held until 10:45, technicians free at 10:30

        book("a", TESLA, monday("10:30")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SLOT_UNAVAILABLE"));
        book("b", TESLA, monday("10:45")).andExpect(status().isCreated());
    }

    @Test
    void aTechnicianCanStartTheNextJobTheMomentTheWorkEndsInAnotherBay() throws Exception {
        long an = db.technician("Tran Van An");
        long cuong = db.technician("Pham Van Cuong");
        // two of the three technicians are busy 09:00-10:30 in two bays; the third bay and a third technician are free
        db.insertAppointment(saigon, db.vehicle(GOLF), db.bay(saigon, "Bay 1"), an, "FULL_SERVICE", monday("09:00"), "CONFIRMED");
        db.insertAppointment(saigon, db.vehicle(PRIUS), db.bay(saigon, "Bay 2"), cuong, "FULL_SERVICE", monday("09:00"), "CONFIRMED");

        book("key-1", HONDA, monday("10:30"))
                .andExpect(status().isCreated());                         // An and Cuong are free again at 10:30; Bay 3 is free
    }

    // ------------------------------------------------------------------ 409: the vehicle

    @Test
    void aVehicleCannotHaveTwoOverlappingAppointments() throws Exception {
        book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated());

        book("key-2", HONDA, monday("10:00"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("VEHICLE_ALREADY_BOOKED"));
    }

    @Test
    void aVehicleMayBeBookedAgainTheMomentItsFirstAppointmentEnds() throws Exception {
        book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated());

        book("key-2", HONDA, monday("10:30")).andExpect(status().isCreated());      // half-open intervals
    }

    // ------------------------------------------------------------------ 403 / 404

    @Test
    void bookingSomeoneElsesVehicleIs403() throws Exception {
        long customerA = db.customerOfVehicle(db.vehicle(HONDA));

        book("key-1", customerA, db.vehicle(GOLF), saigon, fullService, monday("09:00"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("VEHICLE_NOT_OWNED"));
        assertThat(db.count("SELECT count(*) FROM appointment")).isZero();
        assertThat(db.count("SELECT count(*) FROM idempotency_key")).isZero();
    }

    @Test
    void unknownCustomerVehicleDealershipAndServiceAreAll404() throws Exception {
        long vehicle = db.vehicle(HONDA);
        long customer = db.customerOfVehicle(vehicle);

        book("k1", 999_999, vehicle, saigon, fullService, monday("09:00")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.detail").value("Customer 999999 was not found"));
        book("k2", customer, 999_999, saigon, fullService, monday("09:00")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.detail").value("Vehicle 999999 was not found"));
        book("k3", customer, vehicle, 999_999, fullService, monday("09:00")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.detail").value("Dealership 999999 was not found"));
        book("k4", customer, vehicle, saigon, 999_999, monday("09:00")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.detail").value("Service type 999999 was not found"));
        assertThat(db.count("SELECT count(*) FROM idempotency_key")).as("nothing is left claimed").isZero();
    }

    // ------------------------------------------------------------------ 422

    @Test
    void everyBusinessRuleViolationIs422WithAMessageThatNamesTheRule() throws Exception {
        book("k1", HONDA, "2031-02-28T09:00:00+07:00").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.detail").value(containsString("is in the past")));
        book("k2", HONDA, "2031-03-02T09:00:00+07:00").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.detail").value(containsString("closed on SUNDAY")));
        book("k3", HONDA, monday("09:10")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.detail").value(containsString("15-minute boundary")));
        book("k4", HONDA, monday("07:45")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.detail").value(containsString("working hours 08:00-17:00")));
        book("k5", HONDA, monday("15:30")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.detail").value(containsString("bay buffer")));
        book("k6", HONDA, "2031-06-02T09:00:00+07:00").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.detail").value(containsString("90 days ahead")));
        assertThat(db.count("SELECT count(*) FROM appointment")).isZero();
        assertThat(db.count("SELECT count(*) FROM idempotency_key")).as("every key was given back").isZero();
    }

    @Test
    void aStartEarlierTodayIsInThePast() throws Exception {
        clock.set(Instant.parse("2031-03-03T05:00:00Z"));                           // 12:00 in Saigon on the Monday

        book("k1", HONDA, monday("11:00")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.detail").value(containsString("is in the past")));
        book("k2", HONDA, monday("13:00")).andExpect(status().isCreated());
    }

    @Test
    void aServiceTheDealershipCannotPerformIs422() throws Exception {
        jdbc.sql("INSERT INTO bay_type (code, name) VALUES ('PAINT', 'Paint booth')").update();
        jdbc.sql("""
                INSERT INTO service_type (code, name, duration_minutes, buffer_minutes, required_bay_type_id)
                SELECT 'PAINT_JOB', 'Paint job', 240, 30, id FROM bay_type WHERE code = 'PAINT'""").update();
        try {
            long vehicle = db.vehicle(HONDA);

            book("k1", db.customerOfVehicle(vehicle), vehicle, saigon, db.serviceType("PAINT_JOB"), monday("09:00"))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.error.code").value("SERVICE_NOT_AVAILABLE_AT_DEALERSHIP"));
        } finally {
            jdbc.sql("DELETE FROM service_type WHERE code = 'PAINT_JOB'").update();
            jdbc.sql("DELETE FROM bay_type WHERE code = 'PAINT'").update();
        }
    }

    // ------------------------------------------------------------------ 400

    @Test
    void aMissingHeaderOrABadBodyIs400AndNothingIsClaimed() throws Exception {
        mvc.perform(post("/api/v1/appointments").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MISSING_HEADER"));
        mvc.perform(post("/api/v1/appointments").header("Idempotency-Key", "k").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.errors", hasSize(4)));
        assertThat(db.count("SELECT count(*) FROM idempotency_key")).isZero();
    }

    // ------------------------------------------------------------------ observability

    @Test
    void bookingsAndTheirOutcomesAppearInThePrometheusEndpoint() throws Exception {
        book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated());
        book("key-1", HONDA, monday("09:00")).andExpect(status().isCreated());                     // a replay
        book("key-2", HONDA, "2031-03-02T09:00:00+07:00").andExpect(status().isUnprocessableEntity());

        String metrics = mvc.perform(get("/actuator/prometheus").accept(MediaType.TEXT_PLAIN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(metrics)
                .contains("scheduler_bookings_total{")
                .containsPattern("scheduler_bookings_total\\{[^}]*outcome=\"created\"[^}]*\\} [1-9]")
                .containsPattern("scheduler_bookings_total\\{[^}]*outcome=\"replayed\"[^}]*\\} [1-9]")
                .containsPattern("scheduler_bookings_total\\{[^}]*outcome=\"invalid_booking_request\"[^}]*\\} [1-9]")
                .contains("scheduler_booking_duration_seconds_count")
                .as("metrics that come for free from Spring Boot").contains("http_server_requests_seconds_count")
                .contains("hikaricp_connections_active");
    }

    // ------------------------------------------------------------------ the invariants

    @Test
    void afterAnyOfTheseTheDatabaseInvariantsStillHold() throws Exception {
        bookThreeBaysAtNine();
        book("x1", TESLA, monday("09:00"));
        book("x2", HONDA, monday("10:00"));
        book("x3", TESLA, monday("10:45"));

        assertThat(db.overlappingPairs()).isZero();
    }
}
