package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.TimeZone;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.model.WorkingHours;

/**
 * The ORM mapping (entities, JPQL, mapper) checked against real PostgreSQL and the seed data of V2__seed.sql.
 * Each test rolls back, so the changes some of them make to the data do not leak.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class CatalogServiceIT {

    @Autowired CatalogService catalog;
    @Autowired JdbcClient jdbc;

    private long dealershipId(String name) {
        return jdbc.sql("SELECT id FROM dealership WHERE name = :n").param("n", name).query(Long.class).single();
    }

    private long serviceTypeId(String code) {
        return jdbc.sql("SELECT id FROM service_type WHERE code = :c").param("c", code).query(Long.class).single();
    }

    private long technicianId(String name) {
        return jdbc.sql("SELECT id FROM technician WHERE full_name = :n").param("n", name).query(Long.class).single();
    }

    // ------------------------------------------------------------------ guard for an earlier real bug

    @Test
    void testsRunInATimeZoneThatIsNeitherUtcNorTheDevelopersSoZoneBugsCannotHide() {
        // A TIME column once came back shifted by the JVM's offset, but only on machines not running UTC, so CI
        // missed it. pom.xml starts every test JVM in Pacific/Auckland; this keeps that guard from being removed.
        assertThat(TimeZone.getDefault().getID()).isEqualTo("Pacific/Auckland");
    }

    // ------------------------------------------------------------------ dealership and its schedule

    @Test
    void saigonOpensMondayToSaturdayFromEightToFiveWhateverTheJvmTimeZoneIs() {
        Dealership saigon = catalog.getDealership(dealershipId("Keyloop Saigon Motors"));

        assertThat(saigon.name()).isEqualTo("Keyloop Saigon Motors");
        assertThat(saigon.timeZone()).isEqualTo(ZoneId.of("Asia/Ho_Chi_Minh"));
        assertThat(saigon.schedule()).containsOnlyKeys(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY);
        assertThat(saigon.schedule().values())
                .containsOnly(new WorkingHours(LocalTime.of(8, 0), LocalTime.of(17, 0)));
    }

    @Test
    void mumbaiOpensMondayToFridayFromNineToSix() {
        Dealership mumbai = catalog.getDealership(dealershipId("Keyloop Mumbai Motors"));

        assertThat(mumbai.timeZone()).isEqualTo(ZoneId.of("Asia/Kolkata"));
        assertThat(mumbai.schedule()).containsOnlyKeys(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);
        assertThat(mumbai.schedule().get(DayOfWeek.FRIDAY))
                .isEqualTo(new WorkingHours(LocalTime.of(9, 0), LocalTime.of(18, 0)));
    }

    @Test
    void anUnknownDealershipIsNotFound() {
        assertThatThrownBy(() -> catalog.getDealership(999_999))
                .isInstanceOf(ResourceNotFoundException.class).hasMessage("Dealership 999999 was not found");
    }

    // ------------------------------------------------------------------ service types

    @Test
    void aServiceTypeIsMappedWithItsDurationBufferAndRequiredBayType() {
        ServiceType fullService = catalog.getServiceType(serviceTypeId("FULL_SERVICE"));
        long generalBayType = jdbc.sql("SELECT id FROM bay_type WHERE code = 'GENERAL'").query(Long.class).single();

        assertThat(fullService.code()).isEqualTo("FULL_SERVICE");
        assertThat(fullService.name()).isEqualTo("Full service");
        assertThat(fullService.durationMinutes()).isEqualTo(90);
        assertThat(fullService.bufferMinutes()).isEqualTo(15);
        assertThat(fullService.requiredBayTypeId()).isEqualTo(generalBayType);
    }

    @Test
    void anUnknownServiceTypeIsNotFound() {
        assertThatThrownBy(() -> catalog.getServiceType(999_999)).isInstanceOf(ResourceNotFoundException.class);
    }

    // ------------------------------------------------------------------ bays

    @Test
    void activeBaysAreFilteredByDealershipAndBayType() {
        long saigon = dealershipId("Keyloop Saigon Motors");
        long general = jdbc.sql("SELECT id FROM bay_type WHERE code = 'GENERAL'").query(Long.class).single();
        long alignment = jdbc.sql("SELECT id FROM bay_type WHERE code = 'ALIGNMENT'").query(Long.class).single();

        List<Long> generalBays = catalog.getActiveBayIds(saigon, general);

        assertThat(generalBays).hasSize(3).isSorted();
        assertThat(catalog.getActiveBayIds(saigon, alignment)).hasSize(1);
        assertThat(catalog.getActiveBayIds(dealershipId("Keyloop Mumbai Motors"), general)).hasSize(1);
    }

    @Test
    void anInactiveBayIsLeftOut() {
        long saigon = dealershipId("Keyloop Saigon Motors");
        long general = jdbc.sql("SELECT id FROM bay_type WHERE code = 'GENERAL'").query(Long.class).single();
        jdbc.sql("UPDATE service_bay SET active = FALSE WHERE dealership_id = :d AND name = 'Bay 1'")
                .param("d", saigon).update();

        assertThat(catalog.getActiveBayIds(saigon, general)).hasSize(2);
    }

    // ------------------------------------------------------------------ technicians

    @Test
    void qualifiedTechniciansAreThoseWhoHoldTheQualificationAtThatDealership() {
        long saigon = dealershipId("Keyloop Saigon Motors");

        List<Long> fullService = catalog.getQualifiedTechnicianIds(saigon, serviceTypeId("FULL_SERVICE"));

        assertThat(fullService).containsExactlyInAnyOrder(technicianId("Tran Van An"), technicianId("Le Thi Binh"),
                technicianId("Pham Van Cuong"));
        assertThat(fullService).as("returned in id order").isSorted();
        assertThat(catalog.getQualifiedTechnicianIds(saigon, serviceTypeId("WHEEL_ALIGNMENT")))
                .containsExactlyInAnyOrder(technicianId("Tran Van An"), technicianId("Hoang Thi Dung"));
        assertThat(catalog.getQualifiedTechnicianIds(dealershipId("Keyloop Mumbai Motors"),
                serviceTypeId("FULL_SERVICE")))
                .containsExactlyInAnyOrder(technicianId("Rahul Sharma"), technicianId("Priya Patel"));
    }

    @Test
    void anInactiveTechnicianIsLeftOut() {
        jdbc.sql("UPDATE technician SET active = FALSE WHERE full_name = 'Le Thi Binh'").update();

        assertThat(catalog.getQualifiedTechnicianIds(dealershipId("Keyloop Saigon Motors"),
                serviceTypeId("FULL_SERVICE")))
                .containsExactlyInAnyOrder(technicianId("Tran Van An"), technicianId("Pham Van Cuong"));
    }
}
