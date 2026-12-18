package com.keyloop.scheduler.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Business settings: assumptions A7 (slot granularity) and A9 (booking window), and how long an idempotency
 * record is kept and how long an unfinished one may stay claimed before another request can take it over.
 */
@ConfigurationProperties(prefix = "scheduler.booking")
public record BookingProperties(
        @DefaultValue("15") int slotGranularityMinutes,
        @DefaultValue("90") int maxDaysAhead,
        @DefaultValue("24") int idempotencyTtlHours,
        @DefaultValue("30") int idempotencyInProgressTimeoutSeconds) {
}
