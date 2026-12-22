package com.keyloop.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.keyloop.scheduler.support.Db;

/**
 * The README and docs/requests.http use the ids of the sample data. They come from V2__seed.sql on a fresh
 * database, so this test pins them: if a migration ever changes them, this fails instead of the README lying.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SeedDataIT {

    @Autowired JdbcClient jdbc;

    @Test
    void theSampleDataHasTheIdsTheDocumentationUses() {
        Db db = new Db(jdbc);

        assertThat(db.dealership("Keyloop Saigon Motors")).isEqualTo(1);
        assertThat(db.dealership("Keyloop Mumbai Motors")).isEqualTo(2);

        assertThat(db.serviceType("OIL_CHANGE")).isEqualTo(1);
        assertThat(db.serviceType("FULL_SERVICE")).isEqualTo(2);
        assertThat(db.serviceType("WHEEL_ALIGNMENT")).isEqualTo(3);

        assertThat(db.id("SELECT id FROM customer WHERE email = 'nguyen.van.a@example.com'")).isEqualTo(1);
        assertThat(db.id("SELECT id FROM customer WHERE email = 'tran.thi.b@example.com'")).isEqualTo(2);
        assertThat(db.id("SELECT id FROM customer WHERE email = 'anil.kumar@example.com'")).isEqualTo(3);

        assertThat(db.vehicle("JTDKB20U793012345")).as("Toyota Prius of customer 1").isEqualTo(1);
        assertThat(db.vehicle("1HGCM82633A004352")).as("Honda Accord of customer 1").isEqualTo(2);
        assertThat(db.vehicle("WVWZZZ1JZXW000001")).as("Volkswagen Golf of customer 2").isEqualTo(3);
        assertThat(db.vehicle("5YJSA1E26HF000001")).as("Tesla of customer 3").isEqualTo(4);
        assertThat(db.customerOfVehicle(2)).isEqualTo(1);
        assertThat(db.customerOfVehicle(3)).isEqualTo(2);
    }
}
