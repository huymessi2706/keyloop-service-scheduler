package com.keyloop.scheduler.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.keyloop.scheduler.TestcontainersConfiguration;

import jakarta.persistence.EntityManagerFactory;

/**
 * An ORM can quietly turn one request into hundreds of SQL statements (the N+1 problem). This test fixes the
 * budget for the availability endpoint and proves it does not grow with the amount of data.
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AvailabilityQueryBudgetIT {

    /** dealership+schedule, service type, vehicle exists, bays, technicians, busy windows, vehicle windows */
    private static final int BUDGET = 7;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired EntityManagerFactory entityManagerFactory;

    @AfterEach
    void clean() {
        jdbc.sql("DELETE FROM appointment").update();
    }

    private long statementsForOneRequest() throws Exception {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        LocalDate monday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        long saigon = jdbc.sql("SELECT id FROM dealership WHERE name = 'Keyloop Saigon Motors'").query(Long.class).single();
        long oil = jdbc.sql("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'").query(Long.class).single();
        long honda = jdbc.sql("SELECT id FROM vehicle WHERE vin = '1HGCM82633A004352'").query(Long.class).single();

        statistics.clear();
        mvc.perform(get("/api/v1/availability?dealershipId=" + saigon + "&serviceTypeId=" + oil + "&date=" + monday
                        + "&vehicleId=" + honda))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slots").isNotEmpty());
        return statistics.getPrepareStatementCount();
    }

    private void bookEightSequentialOilChanges() {
        long saigon = jdbc.sql("SELECT id FROM dealership WHERE name = 'Keyloop Saigon Motors'").query(Long.class).single();
        LocalDate monday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        OffsetDateTime first = monday.atTime(8, 0).atOffset(ZoneOffset.ofHours(7));
        for (int i = 0; i < 8; i++) {
            OffsetDateTime start = first.plusMinutes(45L * i);
            jdbc.sql("""
                    INSERT INTO appointment (customer_id, vehicle_id, dealership_id, service_type_id, service_bay_id,
                                             technician_id, start_at, end_at, bay_release_at)
                    SELECT v.customer_id, v.id, d.id, st.id, b.id, t.id, :start, :start + interval '45 minutes',
                           :start + interval '45 minutes'
                    FROM vehicle v, dealership d, service_type st, service_bay b, technician t
                    WHERE v.vin = 'WVWZZZ1JZXW000001' AND d.id = :dealership AND st.code = 'OIL_CHANGE'
                      AND b.dealership_id = d.id AND b.name = 'Bay 1' AND t.full_name = 'Tran Van An'""")
                    .param("start", start).param("dealership", saigon).update();
        }
    }

    @Test
    void availabilityStaysWithinTheStatementBudgetAndDoesNotGrowWithTheData() throws Exception {
        long onAnEmptyDay = statementsForOneRequest();

        bookEightSequentialOilChanges();
        long onABusyDay = statementsForOneRequest();

        assertThat(onAnEmptyDay).as("statements on an empty day").isLessThanOrEqualTo(BUDGET);
        assertThat(onABusyDay).as("statements with 8 appointments (no N+1)").isEqualTo(onAnEmptyDay);
    }
}
