package com.keyloop.scheduler.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.keyloop.scheduler.model.Dealership;
import com.keyloop.scheduler.model.ServiceType;
import com.keyloop.scheduler.exception.InvalidBookingRequestException;
import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.exception.ServiceNotAvailableAtDealershipException;
import com.keyloop.scheduler.model.Availability;
import com.keyloop.scheduler.model.Slot;
import com.keyloop.scheduler.service.AvailabilityService;

/**
 * The HTTP contract of GET /api/v1/availability, including every error the endpoint can produce and the shape
 * of the error envelope written by the GlobalExceptionHandler. The service is mocked.
 */
@WebMvcTest(AvailabilityController.class)
class AvailabilityControllerTest {

    private static final String URL = "/api/v1/availability";
    private static final ZoneId SAIGON = ZoneId.of("Asia/Ho_Chi_Minh");

    @Autowired MockMvc mvc;
    @MockitoBean AvailabilityService service;

    private ResultActions request(String query) throws Exception {
        return mvc.perform(get(URL + "?" + query));
    }

    private static final String VALID = "dealershipId=1&serviceTypeId=2&date=2031-03-03";

    // ------------------------------------------------------------------ success

    @Test
    void returnsTheSlotsWithOffsetsInTheDealershipsTimeZone() throws Exception {
        Instant start = Instant.parse("2031-03-03T01:00:00Z");                    // 08:00 in Saigon
        Availability availability = new Availability(new Dealership(1, "Saigon", SAIGON, Map.of()),
                new ServiceType(2, "FULL_SERVICE", "Full service", 90, 15, 7), LocalDate.of(2031, 3, 3), 15,
                List.of(new Slot(start, start.plusSeconds(5400))));
        when(service.getAvailability(1, 2, LocalDate.of(2031, 3, 3), null)).thenReturn(availability);

        request(VALID)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.meta.correlationId").exists())
                .andExpect(jsonPath("$.meta.timestamp").exists())
                .andExpect(jsonPath("$.data.dealershipId").value(1))
                .andExpect(jsonPath("$.data.serviceTypeId").value(2))
                .andExpect(jsonPath("$.data.date").value("2031-03-03"))
                .andExpect(jsonPath("$.data.timeZone").value("Asia/Ho_Chi_Minh"))
                .andExpect(jsonPath("$.data.durationMinutes").value(90))
                .andExpect(jsonPath("$.data.bufferMinutes").value(15))
                .andExpect(jsonPath("$.data.slotGranularityMinutes").value(15))
                .andExpect(jsonPath("$.data.slots[0].startAt").value("2031-03-03T08:00:00+07:00"))
                .andExpect(jsonPath("$.data.slots[0].endAt").value("2031-03-03T09:30:00+07:00"));
    }

    @Test
    void anEmptySlotListIsStillA200() throws Exception {
        when(service.getAvailability(anyLong(), anyLong(), eq(LocalDate.of(2031, 3, 3)), isNull()))
                .thenReturn(new Availability(new Dealership(1, "Saigon", SAIGON, Map.of()),
                        new ServiceType(2, "FULL_SERVICE", "Full service", 90, 15, 7), LocalDate.of(2031, 3, 3), 15,
                        List.of()));

        request(VALID).andExpect(status().isOk()).andExpect(jsonPath("$.data.slots").isEmpty());
    }

    @Test
    void passesTheOptionalVehicleIdToTheService() throws Exception {
        when(service.getAvailability(1, 2, LocalDate.of(2031, 3, 3), 25L)).thenReturn(new Availability(
                new Dealership(1, "Saigon", SAIGON, Map.of()), new ServiceType(2, "X", "X", 60, 0, 7),
                LocalDate.of(2031, 3, 3), 15, List.of()));

        request(VALID + "&vehicleId=25").andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ correlation id

    @Test
    void generatesACorrelationIdWhenTheClientSendsNone() throws Exception {
        when(service.getAvailability(anyLong(), anyLong(), eq(LocalDate.of(2031, 3, 3)), isNull()))
                .thenThrow(new ResourceNotFoundException("Dealership", 1));

        request(VALID).andExpect(header().exists("X-Correlation-Id"));
    }

    @Test
    void theMetaCorrelationIdOfASuccessMatchesTheResponseHeader() throws Exception {
        Availability empty = new Availability(new Dealership(1, "Saigon", SAIGON, Map.of()),
                new ServiceType(2, "X", "X", 60, 0, 7), LocalDate.of(2031, 3, 3), 15, List.of());
        when(service.getAvailability(1, 2, LocalDate.of(2031, 3, 3), null)).thenReturn(empty);

        mvc.perform(get(URL + "?" + VALID).header("X-Correlation-Id", "ok-trace-1"))
                .andExpect(header().string("X-Correlation-Id", "ok-trace-1"))
                .andExpect(jsonPath("$.meta.correlationId").value("ok-trace-1"));
    }

    @Test
    void echoesASaneClientCorrelationIdInTheHeaderAndTheErrorBody() throws Exception {
        when(service.getAvailability(anyLong(), anyLong(), eq(LocalDate.of(2031, 3, 3)), isNull()))
                .thenThrow(new ResourceNotFoundException("Dealership", 1));

        mvc.perform(get(URL + "?" + VALID).header("X-Correlation-Id", "trace-abc.123"))
                .andExpect(header().string("X-Correlation-Id", "trace-abc.123"))
                .andExpect(jsonPath("$.meta.correlationId").value("trace-abc.123"));
    }

    @Test
    void replacesAnUnsafeClientCorrelationIdInsteadOfLoggingIt() throws Exception {
        mvc.perform(get(URL + "?" + VALID).header("X-Correlation-Id", "bad id with spaces\tand tab"))
                .andExpect(header().string("X-Correlation-Id", not(containsString("bad"))));
    }

    // ------------------------------------------------------------------ 400: the request itself is wrong

    @Test
    void aMissingRequiredParameterIs400WithTheParameterName() throws Exception {
        request("serviceTypeId=2&date=2031-03-03")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("dealershipId")));
    }

    @Test
    void everyMissingParameterIsReportedTogetherNotJustTheFirst() throws Exception {
        mvc.perform(get(URL))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors.length()").value(3))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItems("dealershipId", "serviceTypeId", "date")))
                .andExpect(jsonPath("$.error.detail").value(containsString("dealershipId")));
    }

    @Test
    void aMalformedDateIs400() throws Exception {
        request("dealershipId=1&serviceTypeId=2&date=03-03-2031")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("date")));
    }

    @Test
    void aNonNumericIdIs400() throws Exception {
        request("dealershipId=abc&serviceTypeId=2&date=2031-03-03")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("dealershipId")));
    }

    @Test
    void aNonPositiveIdIs400() throws Exception {
        request("dealershipId=0&serviceTypeId=2&date=2031-03-03")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("dealershipId")));
        request("dealershipId=1&serviceTypeId=2&date=2031-03-03&vehicleId=-5")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("vehicleId")));
    }

    // ------------------------------------------------------------------ domain errors

    @Test
    void anUnknownResourceIs404() throws Exception {
        when(service.getAvailability(anyLong(), anyLong(), eq(LocalDate.of(2031, 3, 3)), isNull()))
                .thenThrow(new ResourceNotFoundException("Dealership", 999));

        request(VALID)
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.error.title").value("Resource not found"))
                .andExpect(jsonPath("$.error.detail").value("Dealership 999 was not found"))
                .andExpect(jsonPath("$.error.path").value(URL))
                .andExpect(jsonPath("$.meta.timestamp").exists());
    }

    @Test
    void aBusinessRuleViolationIs422() throws Exception {
        when(service.getAvailability(anyLong(), anyLong(), eq(LocalDate.of(2031, 3, 3)), isNull()))
                .thenThrow(new InvalidBookingRequestException("The date 2031-03-03 is in the past"));

        request(VALID)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("INVALID_BOOKING_REQUEST"))
                .andExpect(jsonPath("$.error.detail").value("The date 2031-03-03 is in the past"));
    }

    @Test
    void aServiceTheDealershipCanNeverPerformIs422() throws Exception {
        when(service.getAvailability(anyLong(), anyLong(), eq(LocalDate.of(2031, 3, 3)), isNull()))
                .thenThrow(new ServiceNotAvailableAtDealershipException("no active bay"));

        request(VALID)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("SERVICE_NOT_AVAILABLE_AT_DEALERSHIP"));
    }

    // ------------------------------------------------------------------ infrastructure errors

    @Test
    void anUnavailableDatabaseIs503WithRetryAfter() throws Exception {
        when(service.getAvailability(anyLong(), anyLong(), eq(LocalDate.of(2031, 3, 3)), isNull()))
                .thenThrow(new DataAccessResourceFailureException("connection refused to db-host:5432"));

        request(VALID)
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "5"))
                .andExpect(jsonPath("$.error.code").value("SERVICE_UNAVAILABLE"))
                .andExpect(content().string(not(containsString("db-host"))));
    }

    @Test
    void anUnexpectedErrorIs500AndNeverLeaksItsMessage() throws Exception {
        when(service.getAvailability(anyLong(), anyLong(), eq(LocalDate.of(2031, 3, 3)), isNull()))
                .thenThrow(new IllegalStateException("password=hunter2 jdbc:postgresql://secret-host"));

        request(VALID)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.meta.correlationId").exists())
                .andExpect(content().string(not(containsString("hunter2"))))
                .andExpect(content().string(not(containsString("secret-host"))));
    }

    // ------------------------------------------------------------------ routing

    @Test
    void anUnknownUrlIs404WithTheSameProblemShape() throws Exception {
        mvc.perform(get("/api/v1/nothing-here"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("HTTP_ERROR"))
                .andExpect(jsonPath("$.meta.correlationId").exists());
    }

    @Test
    void aWrongMethodIs405() throws Exception {
        mvc.perform(post(URL))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.error.code").value("HTTP_ERROR"));
    }
}
