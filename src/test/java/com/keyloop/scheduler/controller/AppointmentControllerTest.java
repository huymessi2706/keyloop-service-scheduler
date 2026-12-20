package com.keyloop.scheduler.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.keyloop.scheduler.exception.ErrorCode;
import com.keyloop.scheduler.exception.IdempotencyKeyReusedException;
import com.keyloop.scheduler.exception.InvalidBookingRequestException;
import com.keyloop.scheduler.exception.ReplayedFailureException;
import com.keyloop.scheduler.exception.RequestInProgressException;
import com.keyloop.scheduler.exception.ResourceNotFoundException;
import com.keyloop.scheduler.exception.SlotUnavailableException;
import com.keyloop.scheduler.exception.VehicleAlreadyBookedException;
import com.keyloop.scheduler.exception.VehicleNotOwnedException;
import com.keyloop.scheduler.model.AppointmentDetails;
import com.keyloop.scheduler.model.AppointmentStatus;
import com.keyloop.scheduler.model.BookingCommand;
import com.keyloop.scheduler.model.BookingResult;
import com.keyloop.scheduler.service.AppointmentService;
import com.keyloop.scheduler.service.BookingService;

/** The HTTP contract of POST /api/v1/appointments and every error the endpoint can produce. */
@WebMvcTest(AppointmentController.class)
class AppointmentControllerTest {

    private static final String URL = "/api/v1/appointments";
    private static final String KEY = "3f1b8f0e-9a53-4a52-9f3f-5d9d6f1c2b11";
    private static final UUID ID = UUID.fromString("6b0c3d8e-6c5a-4a8e-9c0e-0a6b7d3f2a11");
    private static final Instant START = Instant.parse("2031-03-03T02:00:00Z");              // 09:00 in Saigon
    private static final String BODY = """
            {"customerId":10,"vehicleId":25,"dealershipId":1,"serviceTypeId":2,"startAt":"2031-03-03T09:00:00+07:00"}""";
    private static final BookingCommand COMMAND = new BookingCommand(10, 25, 1, 2, START);

    @Autowired MockMvc mvc;
    @MockitoBean BookingService booking;
    @MockitoBean AppointmentService appointments;

    private static AppointmentDetails details() {
        return new AppointmentDetails(ID, AppointmentStatus.CONFIRMED, 0,
                10, "Nguyen Van A", 25, "1HGCM82633A004352", "Honda", "Accord",
                1, "Keyloop Saigon Motors", "Asia/Ho_Chi_Minh",
                2, "FULL_SERVICE", "Full service", 90, 4, "Bay 2", 7, "Tran Van B",
                START, START.plusSeconds(5400), Instant.parse("2031-03-01T10:15:30Z"));
    }

    private ResultActions send(String key, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(URL).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return mvc.perform(request);
    }

    // ------------------------------------------------------------------ success

    @Test
    void aNewBookingIs201WithALocationAndTheAppointmentInTheDealershipsTimeZone() throws Exception {
        when(booking.book(KEY, COMMAND)).thenReturn(new BookingResult(details(), false));

        send(KEY, BODY)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/appointments/" + ID))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(ID.toString()))
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.customer.fullName").value("Nguyen Van A"))
                .andExpect(jsonPath("$.data.vehicle.vin").value("1HGCM82633A004352"))
                .andExpect(jsonPath("$.data.dealership.timeZone").value("Asia/Ho_Chi_Minh"))
                .andExpect(jsonPath("$.data.serviceType.durationMinutes").value(90))
                .andExpect(jsonPath("$.data.serviceBay.name").value("Bay 2"))
                .andExpect(jsonPath("$.data.technician.fullName").value("Tran Van B"))
                .andExpect(jsonPath("$.data.startAt").value("2031-03-03T09:00:00+07:00"))
                .andExpect(jsonPath("$.data.endAt").value("2031-03-03T10:30:00+07:00"))
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.meta.correlationId").exists());
    }

    @Test
    void aRepeatedRequestReturnsTheOriginalResultMarkedAsReplayed() throws Exception {
        when(booking.book(KEY, COMMAND)).thenReturn(new BookingResult(details(), true));

        send(KEY, BODY)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(header().string("Location", "/api/v1/appointments/" + ID))
                .andExpect(jsonPath("$.data.id").value(ID.toString()));
    }

    @Test
    void theStartTimeIsConvertedToTheSameInstantWhateverOffsetItIsWrittenWith() throws Exception {
        when(booking.book(eq(KEY), any())).thenReturn(new BookingResult(details(), false));

        send(KEY, BODY.replace("2031-03-03T09:00:00+07:00", "2031-03-03T02:00:00Z")).andExpect(status().isCreated());

        verify(booking).book(KEY, COMMAND);
    }

    // ------------------------------------------------------------------ 400: the request itself is wrong

    @Test
    void aMissingIdempotencyKeyIs400AndNothingIsBooked() throws Exception {
        send(null, BODY)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MISSING_HEADER"));
        verifyNoInteractions(booking);
    }

    @Test
    void aBlankIdempotencyKeyIs400NamingTheHeaderParameter() throws Exception {
        send("   ", BODY)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("idempotencyKey")));
        verifyNoInteractions(booking);
    }

    @Test
    void anIdempotencyKeyOver128CharactersIs400() throws Exception {
        send("k".repeat(129), BODY).andExpect(status().isBadRequest());
        verifyNoInteractions(booking);
    }

    @Test
    void anIdempotencyKeyOfExactly128CharactersIsAccepted() throws Exception {
        when(booking.book(eq("k".repeat(128)), any())).thenReturn(new BookingResult(details(), false));

        send("k".repeat(128), BODY).andExpect(status().isCreated());
    }

    @Test
    void aBodyThatBreaksValidationIsValidationFailedAndNamesEveryField() throws Exception {
        send(KEY, "{\"customerId\":0,\"vehicleId\":-1,\"serviceTypeId\":2}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.errors[*].field")
                        .value(hasItems("customerId", "vehicleId", "dealershipId", "startAt")));
        verifyNoInteractions(booking);
    }

    @Test
    void aBadHeaderAndABadBodyAreReportedTogetherUnderValidationFailed() throws Exception {
        send("   ", "{\"customerId\":0}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItems("idempotencyKey", "customerId")));
    }

    @Test
    void aStartTimeWithoutAnOffsetIsRejectedBecauseNineOClockMeansNothingWithoutAZone() throws Exception {
        send(KEY, BODY.replace("+07:00", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MALFORMED_REQUEST"));
        verifyNoInteractions(booking);
    }

    @Test
    void malformedJsonIs400() throws Exception {
        send(KEY, "{not json").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void anEmptyBodyIs400() throws Exception {
        mvc.perform(post(URL).header("Idempotency-Key", KEY).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void aNonJsonContentTypeIs415() throws Exception {
        mvc.perform(post(URL).header("Idempotency-Key", KEY).contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType());
    }

    // ------------------------------------------------------------------ the business errors

    private void whenBookingFails(RuntimeException error) {
        when(booking.book(KEY, COMMAND)).thenThrow(error);
    }

    @Test
    void aVehicleOfSomeoneElseIs403() throws Exception {
        whenBookingFails(new VehicleNotOwnedException(25, 10));

        send(KEY, BODY).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("VEHICLE_NOT_OWNED"))
                .andExpect(jsonPath("$.error.detail").value("Vehicle 25 does not belong to customer 10"));
    }

    @Test
    void anUnknownCustomerVehicleDealershipOrServiceIs404() throws Exception {
        whenBookingFails(new ResourceNotFoundException("Vehicle", 25));

        send(KEY, BODY).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void noFreeSlotIs409() throws Exception {
        whenBookingFails(new SlotUnavailableException("nothing free"));

        send(KEY, BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SLOT_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.title").value("Slot no longer available"));
    }

    @Test
    void aVehicleAlreadyBookedIs409() throws Exception {
        whenBookingFails(new VehicleAlreadyBookedException("busy"));

        send(KEY, BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("VEHICLE_ALREADY_BOOKED"));
    }

    @Test
    void aRequestStillInProgressIs409() throws Exception {
        whenBookingFails(new RequestInProgressException("wait"));

        send(KEY, BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REQUEST_IN_PROGRESS"));
    }

    @Test
    void aBusinessRuleViolationIs422() throws Exception {
        whenBookingFails(new InvalidBookingRequestException("The dealership is closed on SUNDAY 2031-03-02"));

        send(KEY, BODY).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("INVALID_BOOKING_REQUEST"))
                .andExpect(jsonPath("$.error.detail").value("The dealership is closed on SUNDAY 2031-03-02"));
    }

    @Test
    void aReusedIdempotencyKeyIs422() throws Exception {
        whenBookingFails(new IdempotencyKeyReusedException("different request"));

        send(KEY, BODY).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void aReplayedFailureKeepsTheStatusAndCodeOfTheOriginalFailure() throws Exception {
        whenBookingFails(new ReplayedFailureException(ErrorCode.SLOT_UNAVAILABLE, "nothing free"));

        send(KEY, BODY).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SLOT_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.detail").value("nothing free"));
    }

    @Test
    void anUnexpectedErrorIs500AndLeaksNothing() throws Exception {
        whenBookingFails(new IllegalStateException("jdbc:postgresql://secret-host password=hunter2"));

        send(KEY, BODY).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(not(containsString("hunter2"))));
    }

    @Test
    void aFailedBookingNeverSendsALocationHeader() throws Exception {
        whenBookingFails(new SlotUnavailableException("nothing free"));

        send(KEY, BODY).andExpect(header().doesNotExist("Location"));
        verify(booking, never()).book(eq("other"), any());
    }

    // ------------------------------------------------------------------ GET /api/v1/appointments/{id}

    @Test
    void anExistingAppointmentIs200WithItsVersionAsTheETag() throws Exception {
        when(appointments.getDetails(ID)).thenReturn(details());

        mvc.perform(get(URL + "/" + ID))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(ID.toString()))
                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.technician.fullName").value("Tran Van B"))
                .andExpect(jsonPath("$.data.startAt").value("2031-03-03T09:00:00+07:00"))
                .andExpect(jsonPath("$.meta.correlationId").exists());
    }

    @Test
    void anUnknownAppointmentIs404() throws Exception {
        when(appointments.getDetails(ID)).thenThrow(new ResourceNotFoundException("Appointment", ID));

        mvc.perform(get(URL + "/" + ID))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.error.detail").value("Appointment " + ID + " was not found"));
    }

    @Test
    void anIdThatIsNotAUuidIs400NamingTheParameter() throws Exception {
        mvc.perform(get(URL + "/not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.error.errors[*].field").value(hasItem("id")));
        verifyNoInteractions(appointments);
    }
}
