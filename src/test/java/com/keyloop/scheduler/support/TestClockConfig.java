package com.keyloop.scheduler.support;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Replaces the application clock so "today" is deterministic. Starts on Saturday 2031-03-01 00:00 UTC, which
 * makes Monday 2031-03-03 and Tuesday 2031-03-04 future days and keeps everything within the 90 day window.
 * Component tests that import this class share one Spring context (and one set of containers).
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestClockConfig {

    public static final Instant START = Instant.parse("2031-03-01T00:00:00Z");

    @Bean
    @Primary
    public MutableClock testClock() {
        return new MutableClock(START);
    }

    /** A clock the test can move; {@code withZone} returns a snapshot, which is all the services need. */
    public static final class MutableClock extends Clock {
        private volatile Instant instant;
        private final ZoneId zone;

        public MutableClock(Instant instant) {
            this(instant, ZoneOffset.UTC);
        }

        private MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        public void set(Instant instant) {
            this.instant = instant;
        }

        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId z) { return new MutableClock(instant, z); }
        @Override public Instant instant() { return instant; }
    }
}
