package com.keyloop.scheduler.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.support.Db;
import com.keyloop.scheduler.support.TestClockConfig;

/**
 * The guarantee this whole service exists for: many requests racing for the same scarce slot never double book it.
 * Real PostgreSQL, real transactions, a start gate so the requests really do collide. Whatever the interleaving,
 * the answers must add up and the three invariants (bay, technician, vehicle) must hold.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, TestClockConfig.class})
class BookingConcurrencyIT {

    private static final String NINE = "2031-03-03T09:00:00+07:00";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    private Db db;
    private long saigon;
    private long fullService;

    /** What one request answered. */
    private record Answer(int status, String body) {
        String code() {
            return status >= 400 ? JsonPath.read(body, "$.error.code") : null;
        }

        String appointmentId() {
            return status == 201 ? JsonPath.read(body, "$.data.id") : null;
        }
    }

    @BeforeEach
    void setUp() {
        db = new Db(jdbc);
        db.clean();
        saigon = db.dealership("Keyloop Saigon Motors");
        fullService = db.serviceType("FULL_SERVICE");
    }

    // ------------------------------------------------------------------ helpers

    private Answer book(String key, long customer, long vehicle, String startAt) throws Exception {
        String body = String.format("{\"customerId\":%d,\"vehicleId\":%d,\"dealershipId\":%d,\"serviceTypeId\":%d,"
                + "\"startAt\":\"%s\"}", customer, vehicle, saigon, fullService, startAt);
        var response = mvc.perform(post("/api/v1/appointments").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        return new Answer(response.getStatus(), response.getContentAsString());
    }

    /**
     * Runs all tasks at the same instant on separate threads and returns their answers. A race must also be quick:
     * without the per-day advisory lock, a contended slot made PostgreSQL resolve a storm of deadlocks, one second
     * each, and a race of 12 took about 38 seconds.
     */
    private List<Answer> race(List<Callable<Answer>> tasks) throws Exception {
        long started = System.nanoTime();
        List<Answer> answers = raceUnmeasured(tasks);
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .as("a race of %d concurrent requests", tasks.size()).isLessThan(Duration.ofSeconds(10));
        return answers;
    }

    private List<Answer> raceUnmeasured(List<Callable<Answer>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Answer>> futures = new ArrayList<>();
        for (Callable<Answer> task : tasks) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return task.call();
            }));
        }
        ready.await();
        go.countDown();
        List<Answer> answers = new ArrayList<>();
        for (Future<Answer> f : futures) {
            answers.add(f.get());
        }
        pool.shutdown();
        return answers;
    }

    /** Different people (each with their own vehicle) all trying to book the same start time. */
    private List<Answer> manyPeopleBookAt(int people, String startAt) throws Exception {
        List<Db.Owner> owners = new ArrayList<>();
        for (int i = 0; i < people; i++) {
            owners.add(db.newOwner());
        }
        List<Callable<Answer>> tasks = new ArrayList<>();
        for (int i = 0; i < people; i++) {
            Db.Owner owner = owners.get(i);
            String key = "person-" + i;
            tasks.add(() -> book(key, owner.customerId(), owner.vehicleId(), startAt));
        }
        return race(tasks);
    }

    private static Map<String, Integer> summary(List<Answer> answers) {
        Map<String, Integer> counts = new TreeMap<>();
        for (Answer a : answers) {
            counts.merge(a.status() + (a.code() == null ? "" : " " + a.code()), 1, Integer::sum);
        }
        return counts;
    }

    private void assertNoServerErrorAndInvariantsHold(List<Answer> answers) {
        assertThat(answers).as("no request may fail with a server error: %s", summary(answers))
                .noneMatch(a -> a.status() >= 500);
        assertThat(db.overlappingPairs()).as("overlapping bookings of a bay, a technician or a vehicle").isZero();
    }

    // ------------------------------------------------------------------ the scarce slot

    @RepeatedTest(5)
    void manyPeopleRacingForTheLastFreeSlotProduceExactlyOneBooking() throws Exception {
        db.clean();
        long an = db.technician("Tran Van An");
        long binh = db.technician("Le Thi Binh");
        // two of the three bays and two of the three technicians are already taken: ONE bay and ONE technician left
        db.insertAppointment(saigon, db.vehicle("1HGCM82633A004352"), db.bay(saigon, "Bay 1"), an, "FULL_SERVICE", NINE, "CONFIRMED");
        db.insertAppointment(saigon, db.vehicle("JTDKB20U793012345"), db.bay(saigon, "Bay 2"), binh, "FULL_SERVICE", NINE, "CONFIRMED");

        List<Answer> answers = manyPeopleBookAt(12, NINE);

        assertThat(summary(answers)).as("12 racers, one slot").containsExactlyInAnyOrderEntriesOf(
                Map.of("201", 1, "409 SLOT_UNAVAILABLE", 11));
        assertThat(db.count("SELECT count(*) FROM appointment WHERE status = 'CONFIRMED'")).isEqualTo(3);
        assertThat(db.count("SELECT count(*) FROM appointment WHERE service_bay_id = ? AND start_at = ?::timestamptz",
                db.bay(saigon, "Bay 3"), NINE)).isEqualTo(1);
        assertNoServerErrorAndInvariantsHold(answers);
    }

    @RepeatedTest(5)
    void whenCapacityIsThreeExactlyThreeOfManyRacersWinAndTheyGetDifferentBaysAndTechnicians() throws Exception {
        db.clean();

        List<Answer> answers = manyPeopleBookAt(12, NINE);

        assertThat(summary(answers)).containsExactlyInAnyOrderEntriesOf(Map.of("201", 3, "409 SLOT_UNAVAILABLE", 9));
        assertThat(db.count("SELECT count(DISTINCT service_bay_id) FROM appointment")).isEqualTo(3);
        assertThat(db.count("SELECT count(DISTINCT technician_id) FROM appointment")).isEqualTo(3);
        assertNoServerErrorAndInvariantsHold(answers);
    }

    // ------------------------------------------------------------------ the same vehicle

    @RepeatedTest(5)
    void oneVehicleRequestedManyTimesAtOnceIsBookedExactlyOnce() throws Exception {
        db.clean();
        Db.Owner owner = db.newOwner();
        List<Callable<Answer>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String key = "same-vehicle-" + i;                                  // different keys: not retries
            tasks.add(() -> book(key, owner.customerId(), owner.vehicleId(), NINE));
        }

        List<Answer> answers = race(tasks);

        assertThat(summary(answers)).containsExactlyInAnyOrderEntriesOf(
                Map.of("201", 1, "409 VEHICLE_ALREADY_BOOKED", 7));
        assertThat(db.count("SELECT count(*) FROM appointment WHERE vehicle_id = ?", owner.vehicleId())).isEqualTo(1);
        assertNoServerErrorAndInvariantsHold(answers);
    }

    // ------------------------------------------------------------------ the same request (retries)

    @RepeatedTest(5)
    void theSameRequestSentManyTimesAtOnceCreatesOneAppointment() throws Exception {
        db.clean();
        Db.Owner owner = db.newOwner();
        List<Callable<Answer>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> book("one-key", owner.customerId(), owner.vehicleId(), NINE));    // the SAME key: retries
        }

        List<Answer> answers = race(tasks);

        assertThat(db.count("SELECT count(*) FROM appointment")).as("one appointment, however many retries").isEqualTo(1);
        // every answer is either the booking itself (same id) or "still in progress, try again"
        Set<String> ids = new HashSet<>();
        for (Answer a : answers) {
            if (a.status() == 201) {
                ids.add(a.appointmentId());
            } else {
                assertThat(a.status()).as(summary(answers).toString()).isEqualTo(409);
                assertThat(a.code()).isEqualTo("REQUEST_IN_PROGRESS");
            }
        }
        assertThat(ids).hasSize(1);
        assertThat(answers).anyMatch(a -> a.status() == 201);
        assertNoServerErrorAndInvariantsHold(answers);
    }

    @Test
    void retriesAfterTheRaceAllReturnTheSameAppointment() throws Exception {
        Db.Owner owner = db.newOwner();
        Answer first = book("settled", owner.customerId(), owner.vehicleId(), NINE);
        assertThat(first.status()).isEqualTo(201);

        List<Callable<Answer>> retries = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            retries.add(() -> book("settled", owner.customerId(), owner.vehicleId(), NINE));
        }
        List<Answer> answers = race(retries);

        assertThat(answers).allMatch(a -> a.status() == 201 && a.appointmentId().equals(first.appointmentId()));
        assertThat(db.count("SELECT count(*) FROM appointment")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ a storm of mixed requests

    @Test
    void aMixedStormAcrossSeveralTimesNeverBreaksAnInvariantNorReturnsAServerError() throws Exception {
        List<Db.Owner> owners = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            owners.add(db.newOwner());
        }
        String[] times = {"09:00", "09:15", "09:30", "10:00", "10:45", "11:00"};
        List<Callable<Answer>> tasks = new ArrayList<>();
        for (int i = 0; i < owners.size(); i++) {
            Db.Owner owner = owners.get(i);
            String start = "2031-03-03T" + times[i % times.length] + ":00+07:00";
            String key = "storm-" + i;
            tasks.add(() -> book(key, owner.customerId(), owner.vehicleId(), start));
        }

        List<Answer> answers = race(tasks);

        assertThat(answers).allMatch(a -> a.status() == 201 || a.status() == 409, summary(answers).toString());
        assertThat(db.count("SELECT count(*) FROM appointment")).isEqualTo(
                answers.stream().filter(a -> a.status() == 201).count());
        assertNoServerErrorAndInvariantsHold(answers);
    }
}
