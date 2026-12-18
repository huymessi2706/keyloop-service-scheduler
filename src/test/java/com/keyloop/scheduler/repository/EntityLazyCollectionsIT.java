package com.keyloop.scheduler.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.entity.DealershipEntity;
import com.keyloop.scheduler.entity.TechnicianEntity;

/**
 * The entities use Lombok's {@code @Data}, which writes toString/equals/hashCode over every field. A lazy
 * collection read outside its transaction throws LazyInitializationException, so those two collections are
 * excluded from the generated methods. This keeps that exclusion from being removed by accident.
 *
 * <p>The test itself is deliberately not {@code @Transactional}: the entity is detached when it comes back.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class EntityLazyCollectionsIT {

    @Autowired DealershipRepository dealerships;
    @Autowired TechnicianRepository technicians;
    @Autowired JdbcClient jdbc;

    @Test
    void aDetachedDealershipCanBePrintedAndComparedWithoutTouchingItsLazySchedule() {
        long id = jdbc.sql("SELECT id FROM dealership WHERE name = 'Keyloop Saigon Motors'")
                .query(Long.class).single();
        DealershipEntity dealership = dealerships.findById(id).orElseThrow();

        assertThatCode(() -> {
            dealership.hashCode();
            dealership.equals(dealerships.findById(id).orElseThrow());
        }).doesNotThrowAnyException();
        assertThat(dealership.toString()).contains("Keyloop Saigon Motors").doesNotContain("workingHours");
    }

    @Test
    void aDetachedTechnicianCanBePrintedAndComparedWithoutTouchingItsLazyQualifications() {
        long id = jdbc.sql("SELECT id FROM technician WHERE full_name = 'Tran Van An'").query(Long.class).single();
        TechnicianEntity technician = technicians.findById(id).orElseThrow();

        assertThatCode(technician::hashCode).doesNotThrowAnyException();
        assertThat(technician.toString()).contains("Tran Van An").doesNotContain("qualifiedFor");
    }
}
