package com.keyloop.scheduler.scheduling.availability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.keyloop.scheduler.catalog.CatalogService;
import com.keyloop.scheduler.catalog.Dealership;
import com.keyloop.scheduler.catalog.ServiceType;
import com.keyloop.scheduler.catalog.WorkingHours;
import com.keyloop.scheduler.common.error.InvalidBookingRequestException;
import com.keyloop.scheduler.common.error.ResourceNotFoundException;
import com.keyloop.scheduler.common.error.ServiceNotAvailableAtDealershipException;
import com.keyloop.scheduler.config.BookingProperties;
import com.keyloop.scheduler.customer.CustomerService;
import com.keyloop.scheduler.scheduling.AppointmentRepository;
import com.keyloop.scheduler.scheduling.AppointmentWindow;
import com.keyloop.scheduler.scheduling.TimeWindow;

/** The orchestration and the business validations around the pure slot rule. Collaborators are mocked. */
@ExtendWith(MockitoExtension.class)
class AvailabilityServiceTest {

    private static final ZoneId SAIGON = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Dealership DEALERSHIP = new Dealership(1, "Saigon Motors", SAIGON);
    private static final ServiceType FULL_SERVICE = new ServiceType(2, "FULL_SERVICE", "Full service", 90, 15, 7);
    private static final WorkingHours HOURS = new WorkingHours(LocalTime.of(8, 0), LocalTime.of(17, 0));
    private static final LocalDate MONDAY = LocalDate.of(2031, 3, 3);

    @Mock CatalogService catalog;
    @Mock CustomerService customers;
    @Mock AppointmentRepository appointments;

    private AvailabilityService service;

    /** 2031-03-01 07:00 in Saigon: well before the Monday being asked about. */
    private static Clock clockAt(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    @BeforeEach
    void setUp() {
        service = newService(clockAt("2031-03-01T00:00:00Z"));
    }

    private AvailabilityService newService(Clock clock) {
        return new AvailabilityService(catalog, customers, appointments, new BookingProperties(15, 90), clock);
    }

    private void givenDealershipAndService() {
        when(catalog.getDealership(1)).thenReturn(DEALERSHIP);
        when(catalog.getServiceType(2)).thenReturn(FULL_SERVICE);
    }

    private void givenResourcesAndHours() {
        when(catalog.getActiveBayIds(1, 7)).thenReturn(List.of(1L, 2L, 3L));
        when(catalog.getQualifiedTechnicianIds(1, 2)).thenReturn(List.of(10L, 11L, 12L));
        when(catalog.getWorkingHours(1, DayOfWeek.MONDAY)).thenReturn(Optional.of(HOURS));
    }

    @Test
    void anUnknownDealershipIsNotFoundAndNothingElseIsQueried() {
        when(catalog.getDealership(1)).thenThrow(new ResourceNotFoundException("Dealership", 1));

        assertThatThrownBy(() -> service.getAvailability(1, 2, MONDAY, null))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(appointments, customers);
    }

    @Test
    void anUnknownVehicleIsNotFound() {
        givenDealershipAndService();
        org.mockito.Mockito.doThrow(new ResourceNotFoundException("Vehicle", 5)).when(customers).requireVehicle(5);

        assertThatThrownBy(() -> service.getAvailability(1, 2, MONDAY, 5L))
                .isInstanceOf(ResourceNotFoundException.class).hasMessageContaining("Vehicle");
        verifyNoInteractions(appointments);
    }

    @Test
    void aDateInThePastIsRejectedUsingTheDealershipsLocalDate() {
        givenDealershipAndService();
        // 18:00 UTC on 3 March is already 01:00 on 4 March in Saigon, so 3 March is "yesterday" there
        AvailabilityService late = newService(clockAt("2031-03-03T18:00:00Z"));

        assertThatThrownBy(() -> late.getAvailability(1, 2, MONDAY, null))
                .isInstanceOf(InvalidBookingRequestException.class).hasMessageContaining("past");
    }

    @Test
    void todayInTheDealershipsZoneIsStillAllowed() {
        givenDealershipAndService();
        givenResourcesAndHours();
        when(appointments.findConfirmedWindows(anyLong(), any(), any())).thenReturn(List.of());
        // 17:30 UTC on 2 March is 00:30 on 3 March in Saigon: 3 March is today
        AvailabilityService justAfterMidnight = newService(clockAt("2031-03-02T17:30:00Z"));

        assertThatCode(() -> justAfterMidnight.getAvailability(1, 2, MONDAY, null)).doesNotThrowAnyException();
    }

    @Test
    void theBookingWindowIncludesTheLastAllowedDayButNotTheNext() {
        givenDealershipAndService();
        when(catalog.getActiveBayIds(1, 7)).thenReturn(List.of(1L));
        when(catalog.getQualifiedTechnicianIds(1, 2)).thenReturn(List.of(10L));
        LocalDate today = LocalDate.of(2031, 3, 1);                       // Saigon local date at the fixed clock
        // today + 90 days is a Friday; the dealership is closed then, which keeps this test about the date only
        when(catalog.getWorkingHours(1, today.plusDays(90).getDayOfWeek())).thenReturn(Optional.empty());

        assertThatCode(() -> service.getAvailability(1, 2, today.plusDays(90), null)).doesNotThrowAnyException();
        assertThatThrownBy(() -> service.getAvailability(1, 2, today.plusDays(91), null))
                .isInstanceOf(InvalidBookingRequestException.class).hasMessageContaining("90 days");
    }

    @Test
    void aDealershipWithoutAnActiveBayOfTheRequiredTypeCannotPerformTheService() {
        givenDealershipAndService();
        when(catalog.getActiveBayIds(1, 7)).thenReturn(List.of());
        when(catalog.getQualifiedTechnicianIds(1, 2)).thenReturn(List.of(10L));

        assertThatThrownBy(() -> service.getAvailability(1, 2, MONDAY, null))
                .isInstanceOf(ServiceNotAvailableAtDealershipException.class).hasMessageContaining("no active bay");
    }

    @Test
    void aDealershipWithoutAQualifiedTechnicianCannotPerformTheService() {
        givenDealershipAndService();
        when(catalog.getActiveBayIds(1, 7)).thenReturn(List.of(1L));
        when(catalog.getQualifiedTechnicianIds(1, 2)).thenReturn(List.of());

        assertThatThrownBy(() -> service.getAvailability(1, 2, MONDAY, null))
                .isInstanceOf(ServiceNotAvailableAtDealershipException.class)
                .hasMessageContaining("qualified technician");
    }

    @Test
    void aClosedWeekdayYieldsNoSlotsAndSkipsTheAppointmentQueries() {
        givenDealershipAndService();
        when(catalog.getActiveBayIds(1, 7)).thenReturn(List.of(1L));
        when(catalog.getQualifiedTechnicianIds(1, 2)).thenReturn(List.of(10L));
        when(catalog.getWorkingHours(1, DayOfWeek.MONDAY)).thenReturn(Optional.empty());

        Availability result = service.getAvailability(1, 2, MONDAY, null);

        assertThat(result.slots()).isEmpty();
        verifyNoInteractions(appointments);
    }

    @Test
    void existingAppointmentsReduceTheSlotsReturned() {
        givenDealershipAndService();
        givenResourcesAndHours();
        Instant nine = MONDAY.atTime(9, 0).atZone(SAIGON).toInstant();
        // every bay and every technician busy 09:00-10:30 (bay released 10:45)
        List<AppointmentWindow> busy = List.of(1L, 2L, 3L).stream()
                .map(i -> new AppointmentWindow(i, 9 + i, 500 + i, nine, nine.plusSeconds(5400), nine.plusSeconds(6300)))
                .toList();
        when(appointments.findConfirmedWindows(anyLong(), any(), any())).thenReturn(busy);

        Availability result = service.getAvailability(1, 2, MONDAY, null);

        assertThat(result.slots().get(0).start()).isEqualTo(MONDAY.atTime(10, 45).atZone(SAIGON).toInstant());
        assertThat(result.dealership()).isEqualTo(DEALERSHIP);
        assertThat(result.serviceType()).isEqualTo(FULL_SERVICE);
        assertThat(result.slotGranularityMinutes()).isEqualTo(15);
    }

    @Test
    void theQueriedWindowIsTheDealershipsOpeningHoursOnThatLocalDay() {
        givenDealershipAndService();
        givenResourcesAndHours();
        when(appointments.findConfirmedWindows(anyLong(), any(), any())).thenReturn(List.of());

        service.getAvailability(1, 2, MONDAY, null);

        verify(appointments).findConfirmedWindows(1, MONDAY.atTime(8, 0).atZone(SAIGON).toInstant(),
                MONDAY.atTime(17, 0).atZone(SAIGON).toInstant());
    }

    @Test
    void whenAVehicleIsGivenItsOwnBusyWindowsAreAppliedAndOtherwiseNotQueried() {
        givenDealershipAndService();
        givenResourcesAndHours();
        when(appointments.findConfirmedWindows(anyLong(), any(), any())).thenReturn(List.of());
        Instant nine = MONDAY.atTime(9, 0).atZone(SAIGON).toInstant();
        when(appointments.findVehicleWindows(anyLong(), any(), any()))
                .thenReturn(List.of(new TimeWindow(nine, nine.plusSeconds(5400))));

        Availability withVehicle = service.getAvailability(1, 2, MONDAY, 5L);

        verify(customers).requireVehicle(5);
        assertThat(withVehicle.slots().get(0).start()).isEqualTo(MONDAY.atTime(10, 30).atZone(SAIGON).toInstant());

        org.mockito.Mockito.clearInvocations(appointments);
        service.getAvailability(1, 2, MONDAY, null);
        org.mockito.Mockito.verify(appointments, org.mockito.Mockito.never()).findVehicleWindows(anyLong(), any(), any());
    }
}
