package com.keyloop.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Proves the invariants of docs/03-database-design.md against a REAL PostgreSQL (not H2, which has no
 * exclusion constraints). These guarantees are what the whole booking design rests on.
 */
@Testcontainers
class DatabaseInvariantsTest {

    private static final String EXCLUSION_VIOLATION = "23P01";
    private static final String DEADLOCK_DETECTED = "40P01";
    private static final String FK_VIOLATION = "23503";
    private static final String CHECK_VIOLATION = "23514";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"));

    // ids resolved from the seed data (V2__seed.sql)
    static long saigon, mumbai, customer, vehicleHonda, vehiclePrius, vehicleGolf;
    static long fullService, wheelAlignment, oilChange;
    static long saigonBay1, saigonBay2, saigonBay3, mumbaiBay1;
    static long techAn, techBinh, techCuong;

    // a Monday in the future, 09:00 Saigon time
    static final OffsetDateTime NINE = OffsetDateTime.of(2031, 3, 3, 9, 0, 0, 0, ZoneOffset.ofHours(7));

    @BeforeAll
    static void migrateAndLoadIds() throws Exception {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .load()
                .migrate();
        try (Connection c = connect()) {
            saigon = id(c, "SELECT id FROM dealership WHERE name = 'Keyloop Saigon Motors'");
            mumbai = id(c, "SELECT id FROM dealership WHERE name = 'Keyloop Mumbai Motors'");
            customer = id(c, "SELECT id FROM customer WHERE email = 'nguyen.van.a@example.com'");
            vehicleHonda = id(c, "SELECT id FROM vehicle WHERE vin = '1HGCM82633A004352'");
            vehiclePrius = id(c, "SELECT id FROM vehicle WHERE vin = 'JTDKB20U793012345'");
            vehicleGolf = id(c, "SELECT id FROM vehicle WHERE vin = 'WVWZZZ1JZXW000001'");
            fullService = id(c, "SELECT id FROM service_type WHERE code = 'FULL_SERVICE'");
            wheelAlignment = id(c, "SELECT id FROM service_type WHERE code = 'WHEEL_ALIGNMENT'");
            oilChange = id(c, "SELECT id FROM service_type WHERE code = 'OIL_CHANGE'");
            saigonBay1 = bay(c, saigon, "Bay 1");
            saigonBay2 = bay(c, saigon, "Bay 2");
            saigonBay3 = bay(c, saigon, "Bay 3");
            mumbaiBay1 = bay(c, mumbai, "Bay 1");
            techAn = id(c, "SELECT id FROM technician WHERE full_name = 'Tran Van An'");
            techBinh = id(c, "SELECT id FROM technician WHERE full_name = 'Le Thi Binh'");
            techCuong = id(c, "SELECT id FROM technician WHERE full_name = 'Pham Van Cuong'");
        }
    }

    @BeforeEach
    void clean() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("DELETE FROM idempotency_key");
            s.execute("DELETE FROM appointment");
        }
    }

    @Test
    void seedMigrationLoads() throws Exception {
        try (Connection c = connect()) {
            assertThat(id(c, "SELECT count(*) FROM service_bay")).isEqualTo(6);
            assertThat(id(c, "SELECT count(*) FROM technician_qualification")).isEqualTo(14);
        }
    }

    @Test
    void sameBayCannotBeBookedTwiceForOverlappingTime() throws Exception {
        insert(saigonBay1, techAn, vehicleHonda, fullService, NINE, 90, 15, "CONFIRMED");

        assertViolation(EXCLUSION_VIOLATION, "ex_appointment_bay_no_overlap",
                () -> insert(saigonBay1, techBinh, vehiclePrius, fullService, NINE.plusMinutes(30), 90, 15, "CONFIRMED"));
    }

    @Test
    void sameTechnicianCannotBeBookedTwiceForOverlappingTime() throws Exception {
        insert(saigonBay1, techAn, vehicleHonda, fullService, NINE, 90, 15, "CONFIRMED");

        assertViolation(EXCLUSION_VIOLATION, "ex_appointment_technician_no_overlap",
                () -> insert(saigonBay2, techAn, vehiclePrius, fullService, NINE.plusMinutes(30), 90, 15, "CONFIRMED"));
    }

    @Test
    void sameVehicleCannotBeBookedTwiceForOverlappingTime() throws Exception {
        insert(saigonBay1, techAn, vehicleHonda, fullService, NINE, 90, 15, "CONFIRMED");

        assertViolation(EXCLUSION_VIOLATION, "ex_appointment_vehicle_no_overlap",
                () -> insert(saigonBay2, techBinh, vehicleHonda, fullService, NINE.plusMinutes(30), 90, 15, "CONFIRMED"));
    }

    @Test
    void backToBackAppointmentsAreAllowedWhenThereIsNoBuffer() throws Exception {
        // OIL_CHANGE: 45 min, no buffer. Second starts exactly when the first ends (half-open ranges, A8).
        insert(saigonBay1, techAn, vehicleHonda, oilChange, NINE, 45, 0, "CONFIRMED");

        assertThatCode(() -> insert(saigonBay1, techAn, vehiclePrius, oilChange, NINE.plusMinutes(45), 45, 0, "CONFIRMED"))
                .doesNotThrowAnyException();
    }

    @Test
    void bufferBlocksTheBayButNotTheTechnician() throws Exception {
        // FULL_SERVICE: 90 min + 15 min buffer. Bay is busy until 10:45, technician until 10:30.
        insert(saigonBay1, techAn, vehicleHonda, fullService, NINE, 90, 15, "CONFIRMED");
        OffsetDateTime tenThirty = NINE.plusMinutes(90);

        // same bay at 10:30 is still inside the buffer -> rejected on the BAY constraint
        assertViolation(EXCLUSION_VIOLATION, "ex_appointment_bay_no_overlap",
                () -> insert(saigonBay1, techBinh, vehiclePrius, fullService, tenThirty, 90, 15, "CONFIRMED"));

        // same technician at 10:30 in another bay is fine: the buffer does not occupy the technician
        assertThatCode(() -> insert(saigonBay2, techAn, vehiclePrius, fullService, tenThirty, 90, 15, "CONFIRMED"))
                .doesNotThrowAnyException();
    }

    @Test
    void cancelledAppointmentNoLongerBlocksTheSlot() throws Exception {
        insert(saigonBay1, techAn, vehicleHonda, fullService, NINE, 90, 15, "CONFIRMED");
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("UPDATE appointment SET status = 'CANCELLED'");
        }

        assertThatCode(() -> insert(saigonBay1, techAn, vehicleHonda, fullService, NINE, 90, 15, "CONFIRMED"))
                .doesNotThrowAnyException();
    }

    @Test
    void bayFromAnotherDealershipIsRejected() {
        // bay belongs to Mumbai, appointment says Saigon
        assertViolation(FK_VIOLATION, "fk_appointment_bay_dealership",
                () -> insert(saigon, mumbaiBay1, techAn, vehicleHonda, fullService, NINE, 90, 15, "CONFIRMED"));
    }

    @Test
    void unqualifiedTechnicianIsRejected() {
        // Le Thi Binh is not qualified for WHEEL_ALIGNMENT
        assertViolation(FK_VIOLATION, "fk_appointment_tech_qualified",
                () -> insert(saigonBay1, techBinh, vehicleHonda, wheelAlignment, NINE, 60, 15, "CONFIRMED"));
    }

    @Test
    void vinContainingForbiddenLettersIsRejected() {
        assertViolation(CHECK_VIOLATION, null, () -> {
            try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO vehicle (customer_id, vin, make, model) VALUES (?, 'WVWZZZ1JZXW00000I', 'X', 'Y')")) {
                ps.setLong(1, customer);
                ps.executeUpdate();
            }
        });
    }

    /**
     * The booking guarantee in its rawest form: many concurrent transactions try to take the same bay for the
     * same time. The database must let exactly one through, whatever the application does.
     */
    @Test
    void concurrentInsertsForTheSameBayAndTimeLetExactlyOneSucceed() throws Exception {
        int threads = 12;
        long[] technicians = {techAn, techBinh, techCuong};
        List<Long> vehicles = createVehicles(threads);

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            long vehicle = vehicles.get(i);
            long tech = technicians[i % technicians.length];
            results.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                try {
                    insert(saigonBay3, tech, vehicle, fullService, NINE, 90, 15, "CONFIRMED");
                    return "OK";
                } catch (PSQLException e) {
                    return e.getSQLState();
                }
            }));
        }
        ready.await();
        go.countDown();

        java.util.Map<String, Integer> outcomes = new java.util.TreeMap<>();
        for (Future<String> f : results) {
            outcomes.merge(f.get(), 1, Integer::sum);
        }
        pool.shutdown();
        System.out.println("CONCURRENCY OUTCOMES: " + outcomes);

        assertThat(outcomes.getOrDefault("OK", 0)).as("exactly one booking wins the bay (%s)", outcomes).isEqualTo(1);
        assertThat(outcomes.keySet()).as("every loser is refused by the database, never silently accepted")
                .isSubsetOf("OK", EXCLUSION_VIOLATION, DEADLOCK_DETECTED);
        try (Connection c = connect()) {
            assertThat(id(c, "SELECT count(*) FROM appointment WHERE service_bay_id = " + saigonBay3)).isEqualTo(1);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static Connection connect() throws SQLException {
        return java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static long id(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static long bay(Connection c, long dealership, String name) throws SQLException {
        return id(c, "SELECT id FROM service_bay WHERE dealership_id = " + dealership + " AND name = '" + name + "'");
    }

    private static void insert(long bay, long tech, long vehicle, long service, OffsetDateTime start,
                               int durationMinutes, int bufferMinutes, String status) throws SQLException {
        insert(saigon, bay, tech, vehicle, service, start, durationMinutes, bufferMinutes, status);
    }

    private static void insert(long dealership, long bay, long tech, long vehicle, long service, OffsetDateTime start,
                               int durationMinutes, int bufferMinutes, String status) throws SQLException {
        OffsetDateTime end = start.plusMinutes(durationMinutes);
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO appointment (customer_id, vehicle_id, dealership_id, service_type_id, service_bay_id,
                                         technician_id, start_at, end_at, bay_release_at, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
            ps.setLong(1, customer);
            ps.setLong(2, vehicle);
            ps.setLong(3, dealership);
            ps.setLong(4, service);
            ps.setLong(5, bay);
            ps.setLong(6, tech);
            ps.setObject(7, start);
            ps.setObject(8, end);
            ps.setObject(9, end.plusMinutes(bufferMinutes));
            ps.setString(10, status);
            ps.executeUpdate();
        }
    }

    private static List<Long> createVehicles(int n) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Connection c = connect()) {
            for (int i = 0; i < n; i++) {
                String vin = String.format("TESTVAN%010d", i);
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO vehicle (customer_id, vin, make, model) VALUES (?, ?, 'Test', 'Car') "
                                + "ON CONFLICT (vin) DO NOTHING")) {
                    ps.setLong(1, customer);
                    ps.setString(2, vin);
                    ps.executeUpdate();
                }
                ids.add(id(c, "SELECT id FROM vehicle WHERE vin = '" + vin + "'"));
            }
        }
        return ids;
    }

    @FunctionalInterface
    private interface SqlAction {
        void run() throws Exception;
    }

    private static void assertViolation(String sqlState, String constraint, SqlAction action) {
        try {
            action.run();
        } catch (PSQLException e) {
            assertThat(e.getSQLState()).isEqualTo(sqlState);
            if (constraint != null) {
                assertThat(e.getServerErrorMessage().getConstraint()).isEqualTo(constraint);
            }
            return;
        } catch (Exception e) {
            throw new AssertionError("unexpected exception " + e, e);
        }
        throw new AssertionError("expected SQLSTATE " + sqlState + " but the statement succeeded");
    }
}
