package com.keyloop.scheduler.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.keyloop.scheduler.config.BookingProperties;
import com.keyloop.scheduler.entity.IdempotencyKeyEntity;
import com.keyloop.scheduler.entity.IdempotencyKeyId;
import com.keyloop.scheduler.exception.ErrorCode;
import com.keyloop.scheduler.exception.IdempotencyKeyReusedException;
import com.keyloop.scheduler.exception.RequestInProgressException;
import com.keyloop.scheduler.model.IdempotencyDecision;
import com.keyloop.scheduler.model.IdempotencyStatus;
import com.keyloop.scheduler.repository.IdempotencyKeyRepository;

/** The decisions of the idempotency check, with the repository mocked. Real concurrency is in the IT. */
@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    private static final Instant NOW = Instant.parse("2031-03-01T00:00:00Z");
    private static final String KEY = "key-1";
    private static final String HASH = "a".repeat(64);

    @Mock IdempotencyKeyRepository keys;
    private IdempotencyService service;

    @BeforeEach
    void setUp() {
        service = new IdempotencyService(keys, new BookingProperties(15, 90, 24, 30),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static IdempotencyKeyEntity existing(String hash, IdempotencyStatus status, UUID appointment,
                                                 String failureCode, String failureDetail) {
        IdempotencyKeyEntity e = newEntity();
        e.setCustomerId(10L);
        e.setIdempotencyKey(KEY);
        e.setRequestHash(hash);
        e.setStatus(status);
        e.setAppointmentId(appointment);
        e.setFailureCode(failureCode);
        e.setFailureDetail(failureDetail);
        return e;
    }

    private static IdempotencyKeyEntity newEntity() {
        try {
            var c = IdempotencyKeyEntity.class.getDeclaredConstructor();
            c.setAccessible(true);
            return c.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aNewKeyIsClaimedAndTheRequestProceeds() {
        when(keys.claim(anyLong(), anyString(), anyString(), any(), any())).thenReturn(1);

        assertThat(service.begin(10, KEY, HASH)).isInstanceOf(IdempotencyDecision.Proceed.class);
        verify(keys, never()).findById(any());
    }

    @Test
    void theClaimExpiresAfterTheConfiguredTimeToLiveAndStaleClaimsAreReclaimedAfterTheTimeout() {
        when(keys.claim(anyLong(), anyString(), anyString(), any(), any())).thenReturn(1);

        service.begin(10, KEY, HASH);

        verify(keys).deleteReclaimable(10, KEY, NOW, NOW.minusSeconds(30));
        verify(keys).claim(10, KEY, HASH, NOW, NOW.plusSeconds(24 * 3600));
    }

    @Test
    void aFinishedIdenticalRequestReplaysItsAppointment() {
        UUID appointment = UUID.randomUUID();
        when(keys.claim(anyLong(), anyString(), anyString(), any(), any())).thenReturn(0);
        when(keys.findById(new IdempotencyKeyId(10L, KEY)))
                .thenReturn(Optional.of(existing(HASH, IdempotencyStatus.COMPLETED, appointment, null, null)));

        assertThat(service.begin(10, KEY, HASH)).isEqualTo(new IdempotencyDecision.ReplaySuccess(appointment));
    }

    @Test
    void aFinishedIdenticalRequestThatFailedReplaysItsFailure() {
        when(keys.claim(anyLong(), anyString(), anyString(), any(), any())).thenReturn(0);
        when(keys.findById(new IdempotencyKeyId(10L, KEY))).thenReturn(Optional.of(
                existing(HASH, IdempotencyStatus.COMPLETED, null, "SLOT_UNAVAILABLE", "taken")));

        assertThat(service.begin(10, KEY, HASH))
                .isEqualTo(new IdempotencyDecision.ReplayFailure(ErrorCode.SLOT_UNAVAILABLE, "taken"));
    }

    @Test
    void anIdenticalRequestStillBeingProcessedIsToldToWait() {
        when(keys.claim(anyLong(), anyString(), anyString(), any(), any())).thenReturn(0);
        when(keys.findById(new IdempotencyKeyId(10L, KEY)))
                .thenReturn(Optional.of(existing(HASH, IdempotencyStatus.IN_PROGRESS, null, null, null)));

        assertThatThrownBy(() -> service.begin(10, KEY, HASH)).isInstanceOf(RequestInProgressException.class);
    }

    @Test
    void theSameKeyForADifferentRequestIsRejectedWhateverItsStatus() {
        when(keys.claim(anyLong(), anyString(), anyString(), any(), any())).thenReturn(0);
        when(keys.findById(new IdempotencyKeyId(10L, KEY)))
                .thenReturn(Optional.of(existing("b".repeat(64), IdempotencyStatus.COMPLETED, UUID.randomUUID(), null, null)));

        assertThatThrownBy(() -> service.begin(10, KEY, HASH)).isInstanceOf(IdempotencyKeyReusedException.class);
    }

    @Test
    void aRecordThatVanishesBetweenTheClaimAndTheReadIsClaimedAgain() {
        when(keys.claim(anyLong(), anyString(), anyString(), any(), any())).thenReturn(0, 1);
        when(keys.findById(new IdempotencyKeyId(10L, KEY))).thenReturn(Optional.empty());

        assertThat(service.begin(10, KEY, HASH)).isInstanceOf(IdempotencyDecision.Proceed.class);
    }

    @Test
    void aKeyThatKeepsChangingHandsEndsAsInProgressRatherThanLoopingForever() {
        when(keys.claim(anyLong(), anyString(), anyString(), any(), any())).thenReturn(0);
        when(keys.findById(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.begin(10, KEY, HASH)).isInstanceOf(RequestInProgressException.class);
    }

    @Test
    void completingAClaimThatWasLostFailsSoTheBookingTransactionRollsBack() {
        UUID appointment = UUID.randomUUID();
        when(keys.complete(10, KEY, appointment)).thenReturn(0);

        assertThatThrownBy(() -> service.complete(10, KEY, appointment))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("claim");
    }

    @Test
    void completingOurOwnClaimSucceeds() {
        UUID appointment = UUID.randomUUID();
        when(keys.complete(10, KEY, appointment)).thenReturn(1);

        service.complete(10, KEY, appointment);

        verify(keys).complete(10, KEY, appointment);
    }

    @Test
    void failingStoresTheCodeAndTheDetail() {
        service.fail(10, KEY, ErrorCode.VEHICLE_ALREADY_BOOKED, "busy");

        verify(keys).fail(eq(10L), eq(KEY), eq("VEHICLE_ALREADY_BOOKED"), eq("busy"));
    }

    @Test
    void releasingGivesTheKeyBack() {
        service.release(10, KEY);

        verify(keys).release(10, KEY);
    }
}
