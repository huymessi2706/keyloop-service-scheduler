package com.keyloop.scheduler.dto.response;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import com.keyloop.scheduler.common.web.CorrelationIdFilter;

class ApiResponseTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void okCarriesTheDataAndNoError() {
        ApiResponse<String> response = ApiResponse.ok("payload");

        assertThat(response.success()).isTrue();
        assertThat(response.data()).isEqualTo("payload");
        assertThat(response.error()).isNull();
        assertThat(response.meta().timestamp()).isNotNull();
    }

    @Test
    void failureCarriesTheErrorAndNoData() {
        ApiError error = new ApiError("SLOT_UNAVAILABLE", "Slot no longer available", "taken", "/x", null);

        ApiResponse<Void> response = ApiResponse.failure(error);

        assertThat(response.success()).isFalse();
        assertThat(response.data()).isNull();
        assertThat(response.error()).isSameAs(error);
    }

    @Test
    void metaTakesTheCorrelationIdFromTheLoggingContext() {
        MDC.put(CorrelationIdFilter.MDC_KEY, "trace-9");

        assertThat(ApiResponse.ok("x").meta().correlationId()).isEqualTo("trace-9");
    }

    @Test
    void metaHasNoCorrelationIdOutsideARequest() {
        assertThat(ApiResponse.ok("x").meta().correlationId()).isNull();
    }
}
