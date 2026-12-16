package com.keyloop.scheduler.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Business settings behind assumptions A7 (slot granularity) and A9 (booking window). */
@ConfigurationProperties(prefix = "scheduler.booking")
public record BookingProperties(
        @DefaultValue("15") int slotGranularityMinutes,
        @DefaultValue("90") int maxDaysAhead) {
}
