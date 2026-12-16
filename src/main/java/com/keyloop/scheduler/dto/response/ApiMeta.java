package com.keyloop.scheduler.dto.response;

import java.time.Instant;

import org.slf4j.MDC;

import com.keyloop.scheduler.common.web.CorrelationIdFilter;

/** Request-level information attached to every response, successful or not. */
public record ApiMeta(String correlationId, Instant timestamp) {

    /** Captures the current request's correlation id (set by {@link CorrelationIdFilter}) and the current time. */
    public static ApiMeta now() {
        return new ApiMeta(MDC.get(CorrelationIdFilter.MDC_KEY), Instant.now());
    }
}
