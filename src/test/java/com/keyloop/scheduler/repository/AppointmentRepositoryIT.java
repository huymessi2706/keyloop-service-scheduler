package com.keyloop.scheduler.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.model.AppointmentWindow;
import com.keyloop.scheduler.model.TimeWindow;

/**
 * The two read queries behind availability, with their half-open boundaries, against real PostgreSQL.
 * Rows are inserted with plain SQL inside the test transaction and rolled back afterwards.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class AppointmentRepositoryIT {

    private static final Instant NINE = Instant.parse("2031-03-03T02:00:00Z");              // 09:00 in Saigon
    private static final Instant TEN_THIRTY = NINE.plusSeconds(90 * 60);                     // work ends
    private static final Instant TEN_FORTY_FIVE = TEN_THIRTY.plusSeconds(15 * 60);           // bay released

    @Autowired AppointmentRepository appointments;
    @Autowired JdbcClient jdbc;

    long saigon, mumbai, honda, prius, bay1, bay2, mumbaiBay1, an, binh, rahul, fullService;

    @BeforeEach
    void ids() {
        saigon = one("SELECT id FROM dealership WHERE name = 'Keyloop Saigon Motors'");
        mumbai = one("SELECT id FROM dealership WHERE name = 'Keyloop Mumbai Motors'");
        honda = one("SELECT id FROM vehicle WHERE vin = '1HGCM82633A004352'");
        prius = one("SELECT id FROM vehicle WHERE vin = 'JTDKB20U793012345'");
        bay1 = one("SELECT id FROM service_bay WHERE dealership_id = " + saigon + " AND name = 'Bay 1'");
        bay2 = one("SELECT id FROM service_bay WHERE dealership_id = " + saigon + " AND name = 'Bay 2'");
        mumbaiBay1 = one("SELECT id FROM service_bay WHERE dealership_id = " + mumbai + " AND name = 'Bay 1'");
        an = one("SELECT id FROM technician WHERE full_name = 'Tran Van An'");
        binh = one("SELECT id FROM technician WHERE full_name = 'Le Thi Binh'");
        rahul = one("SELECT id FROM technician WHERE full_name = 'Rahul Sharma'");
        fullService = one("SELECT id FROM service_type WHERE code = 'FULL_SERVICE'");
    }

    private long one(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private void insert(long dealership, long vehicle, long bay, long technician, String status) {
        jdbc.sql("""
                INSERT INTO appointment (customer_id, vehicle_id, dealership_id, service_type_id, service_bay_id,
                                         technician_id, start_at, end_at, bay_release_at, status)
                SELECT v.customer_id, v.id, :dealership, :service, :bay, :technician,
                       :start, :end, :release, :status
                FROM vehicle v WHERE v.id = :vehicle""")
                .param("dealership", dealership).param("service", fullService).param("bay", bay)
                .param("technician", technician).param("vehicle", vehicle)
                .param("start", java.time.OffsetDateTime.ofInstant(NINE, java.time.ZoneOffset.UTC))
                .param("end", java.time.OffsetDateTime.ofInstant(TEN_THIRTY, java.time.ZoneOffset.UTC))
                .param("release", java.time.OffsetDateTime.ofInstant(TEN_FORTY_FIVE, java.time.ZoneOffset.UTC))
                .param("status", status)
                .update();
    }

    private static final Instant FAR_BEFORE = NINE.minusSeconds(86_400);
    private static final Instant FAR_AFTER = NINE.plusSeconds(86_400);

    // ------------------------------------------------------------------ findConfirmedWindows

    @Test
    void confirmedWindowsAreProjectedIntoTheReadModelWithBayAndTechnicianTimesApart() {
        insert(saigon, honda, bay1, an, "CONFIRMED");

        List<AppointmentWindow> windows = appointments.findConfirmedWindows(saigon, FAR_BEFORE, FAR_AFTER);

        assertThat(windows).containsExactly(new AppointmentWindow(bay1, an, honda, NINE, TEN_THIRTY, TEN_FORTY_FIVE));
    }

    @Test
    void cancelledAppointmentsAndOtherDealershipsAreNotReturned() {
        insert(saigon, honda, bay1, an, "CANCELLED");
        insert(mumbai, prius, mumbaiBay1, rahul, "CONFIRMED");

        assertThat(appointments.findConfirmedWindows(saigon, FAR_BEFORE, FAR_AFTER)).isEmpty();
    }

    @Test
    void theBayReleaseTimeDecidesWhetherAWindowTouchesTheRangeAndTheBoundaryIsExclusive() {
        insert(saigon, honda, bay1, an, "CONFIRMED");

        // the bay is held until 10:45 (half-open): a range starting exactly then no longer touches it
        assertThat(appointments.findConfirmedWindows(saigon, TEN_FORTY_FIVE, FAR_AFTER)).isEmpty();
        assertThat(appointments.findConfirmedWindows(saigon, TEN_FORTY_FIVE.minusSeconds(1), FAR_AFTER)).hasSize(1);
        // and a range ending exactly when the appointment starts does not touch it either
        assertThat(appointments.findConfirmedWindows(saigon, FAR_BEFORE, NINE)).isEmpty();
        assertThat(appointments.findConfirmedWindows(saigon, FAR_BEFORE, NINE.plusSeconds(1))).hasSize(1);
    }

    // ------------------------------------------------------------------ findVehicleWindows

    @Test
    void aVehiclesWindowsCoverTheWorkOnlyNotTheBayBuffer() {
        insert(saigon, honda, bay1, an, "CONFIRMED");

        assertThat(appointments.findVehicleWindows(honda, FAR_BEFORE, FAR_AFTER))
                .containsExactly(new TimeWindow(NINE, TEN_THIRTY));
        // the vehicle is free again at 10:30 even though the bay is held until 10:45
        assertThat(appointments.findVehicleWindows(honda, TEN_THIRTY, FAR_AFTER)).isEmpty();
        assertThat(appointments.findVehicleWindows(honda, TEN_THIRTY.minusSeconds(1), FAR_AFTER)).hasSize(1);
    }

    @Test
    void vehicleWindowsIgnoreOtherVehiclesAndCancelledAppointmentsButSpanDealerships() {
        insert(mumbai, honda, mumbaiBay1, rahul, "CONFIRMED");            // same vehicle, another dealership
        insert(saigon, prius, bay2, binh, "CONFIRMED");                   // another vehicle
        insert(saigon, honda, bay1, an, "CANCELLED");                     // cancelled

        assertThat(appointments.findVehicleWindows(honda, FAR_BEFORE, FAR_AFTER)).hasSize(1);
    }
}
