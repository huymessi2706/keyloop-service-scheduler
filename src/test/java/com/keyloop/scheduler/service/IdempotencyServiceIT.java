package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.exception.ErrorCode;
import com.keyloop.scheduler.exception.IdempotencyKeyReusedException;
import com.keyloop.scheduler.exception.RequestInProgressException;
import com.keyloop.scheduler.model.IdempotencyDecision;
import com.keyloop.scheduler.support.Db;
import com.keyloop.scheduler.support.TestClockConfig;

/** The idempotency check against real PostgreSQL, including many callers racing for the same key. */
@SpringBootTest
@Import({TestcontainersConfiguration.class, TestClockConfig.class})
class IdempotencyServiceIT {

    private static final String HASH = "a".repeat(64);
    private static final String OTHER_HASH = "b".repeat(64);

    @Autowired IdempotencyService idempotency;
    @Autowired JdbcClient jdbc;
    @Autowired TestClockConfig.MutableClock clock;

    private Db db;
    private long customer;
    private long otherCustomer;
    private long vehicle;

    @BeforeEach
    void setUp() {
        db = new Db(jdbc);
        db.clean();
        clock.set(TestClockConfig.START);
        vehicle = db.vehicle("1HGCM82633A004352");
        customer = db.customerOfVehicle(vehicle);
        otherCustomer = db.customerOfVehicle(db.vehicle("WVWZZZ1JZXW000001"));
    }

    private UUID existingAppointment() {
        long dealership = db.dealership("Keyloop Saigon Motors");
        db.insertAppointment(dealership, vehicle, db.bay(dealership, "Bay 1"), db.technician("Tran Van An"),
                "FULL_SERVICE", "2031-03-03T09:00:00+07:00", "CONFIRMED");
        return jdbc.sql("SELECT id FROM appointment LIMIT 1").query(UUID.class).single();
    }

    private void setClaimAge(String key, Instant createdAt, Instant expiresAt) {
        jdbc.sql("UPDATE idempotency_key SET created_at = ?, expires_at = ? WHERE customer_id = ? AND idempotency_key = ?")
                .params(OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC), OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC),
                        customer, key).update();
    }

    @Test
    void aNewKeyIsClaimedAndRecordedAsInProgress() {
        assertThat(idempotency.begin(customer, "k1", HASH)).isInstanceOf(IdempotencyDecision.Proceed.class);

        assertThat(jdbc.sql("SELECT status FROM idempotency_key WHERE idempotency_key = 'k1'").query(String.class).single())
                .isEqualTo("IN_PROGRESS");
    }

    @Test
    void aSecondCallWhileTheFirstIsUnfinishedIsToldToWait() {
        idempotency.begin(customer, "k1", HASH);

        assertThatThrownBy(() -> idempotency.begin(customer, "k1", HASH)).isInstanceOf(RequestInProgressException.class);
    }

    @Test
    void theSameKeyWithADifferentRequestIsRejected() {
        idempotency.begin(customer, "k1", HASH);

        assertThatThrownBy(() -> idempotency.begin(customer, "k1", OTHER_HASH))
                .isInstanceOf(IdempotencyKeyReusedException.class);
    }

    @Test
    void aSuccessIsReplayedAsTheSameAppointment() {
        UUID appointment = existingAppointment();
        idempotency.begin(customer, "k1", HASH);
        idempotency.complete(customer, "k1", appointment);

        assertThat(idempotency.begin(customer, "k1", HASH)).isEqualTo(new IdempotencyDecision.ReplaySuccess(appointment));
    }

    @Test
    void aStoredBusinessFailureIsReplayedWithItsCodeAndDetail() {
        idempotency.begin(customer, "k1", HASH);
        idempotency.fail(customer, "k1", ErrorCode.SLOT_UNAVAILABLE, "nothing free");

        assertThat(idempotency.begin(customer, "k1", HASH))
                .isEqualTo(new IdempotencyDecision.ReplayFailure(ErrorCode.SLOT_UNAVAILABLE, "nothing free"));
    }

    @Test
    void aFinishedKeyStillRejectsADifferentRequest() {
        idempotency.begin(customer, "k1", HASH);
        idempotency.fail(customer, "k1", ErrorCode.SLOT_UNAVAILABLE, "x");

        assertThatThrownBy(() -> idempotency.begin(customer, "k1", OTHER_HASH))
                .isInstanceOf(IdempotencyKeyReusedException.class);
    }

    @Test
    void aReleasedKeyCanBeUsedAgainEvenForADifferentRequest() {
        idempotency.begin(customer, "k1", HASH);
        idempotency.release(customer, "k1");

        assertThat(idempotency.begin(customer, "k1", OTHER_HASH)).isInstanceOf(IdempotencyDecision.Proceed.class);
    }

    @Test
    void releasingNeverRemovesAFinishedRecord() {
        UUID appointment = existingAppointment();
        idempotency.begin(customer, "k1", HASH);
        idempotency.complete(customer, "k1", appointment);

        idempotency.release(customer, "k1");

        assertThat(idempotency.begin(customer, "k1", HASH)).isEqualTo(new IdempotencyDecision.ReplaySuccess(appointment));
    }

    @Test
    void keysBelongToACustomerSoTwoCustomersMayUseTheSameString() {
        assertThat(idempotency.begin(customer, "shared", HASH)).isInstanceOf(IdempotencyDecision.Proceed.class);
        assertThat(idempotency.begin(otherCustomer, "shared", HASH)).isInstanceOf(IdempotencyDecision.Proceed.class);
    }

    // ------------------------------------------------------------------ time

    @Test
    void anExpiredRecordIsForgottenAndTheKeyIsFreshAgain() {
        UUID appointment = existingAppointment();
        idempotency.begin(customer, "k1", HASH);
        idempotency.complete(customer, "k1", appointment);
        setClaimAge("k1", TestClockConfig.START.minusSeconds(200_000), TestClockConfig.START.minusSeconds(1));

        assertThat(idempotency.begin(customer, "k1", OTHER_HASH)).isInstanceOf(IdempotencyDecision.Proceed.class);
    }

    @Test
    void anUnfinishedClaimThatIsStaleCanBeTakenOverBecauseItsOwnerPresumablyCrashed() {
        idempotency.begin(customer, "k1", HASH);
        setClaimAge("k1", TestClockConfig.START.minusSeconds(31), TestClockConfig.START.plusSeconds(3600));   // timeout is 30 s

        assertThat(idempotency.begin(customer, "k1", HASH)).isInstanceOf(IdempotencyDecision.Proceed.class);
    }

    @Test
    void anUnfinishedClaimThatIsStillFreshIsNotTakenOver() {
        idempotency.begin(customer, "k1", HASH);
        setClaimAge("k1", TestClockConfig.START.minusSeconds(29), TestClockConfig.START.plusSeconds(3600));

        assertThatThrownBy(() -> idempotency.begin(customer, "k1", HASH)).isInstanceOf(RequestInProgressException.class);
    }

    @Test
    void aSlowRequestWhoseClaimWasTakenOverCannotCompleteSoItCannotCreateASecondAppointment() {
        UUID appointment = existingAppointment();
        idempotency.begin(customer, "k1", HASH);                                      // the slow owner
        setClaimAge("k1", TestClockConfig.START.minusSeconds(31), TestClockConfig.START.plusSeconds(3600));
        idempotency.begin(customer, "k1", HASH);                                      // someone takes over, owns a new claim
        jdbc.sql("DELETE FROM idempotency_key WHERE idempotency_key = 'k1'").update();   // ... which is then gone

        assertThatThrownBy(() -> idempotency.complete(customer, "k1", appointment))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("lost");
    }

    // ------------------------------------------------------------------ the database refuses nonsense

    @Test
    void theDatabaseRefusesARecordThatIsCompletedWithoutAnyOutcome() {
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO idempotency_key (customer_id, idempotency_key, request_hash, status, created_at, expires_at)
                VALUES (?, 'bad', ?, 'COMPLETED', now(), now())""").params(customer, HASH).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ------------------------------------------------------------------ concurrency

    @Test
    void manyCallersRacingForOneKeyLetExactlyOneProceedAndTheRestWait() throws Exception {
        int callers = 12;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            results.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                try {
                    return idempotency.begin(customer, "race", HASH) instanceof IdempotencyDecision.Proceed
                            ? "PROCEED" : "OTHER";
                } catch (RequestInProgressException e) {
                    return "IN_PROGRESS";
                }
            }));
        }
        ready.await();
        go.countDown();

        List<String> outcomes = new ArrayList<>();
        for (Future<String> f : results) {
            outcomes.add(f.get());
        }
        pool.shutdown();

        assertThat(outcomes).filteredOn("PROCEED"::equals).hasSize(1);
        assertThat(outcomes).filteredOn("IN_PROGRESS"::equals).hasSize(callers - 1);
        assertThat(db.count("SELECT count(*) FROM idempotency_key WHERE idempotency_key = 'race'")).isEqualTo(1);
    }
}
