package com.keyloop.scheduler.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.keyloop.scheduler.config.BookingProperties;
import com.keyloop.scheduler.entity.IdempotencyKeyEntity;
import com.keyloop.scheduler.entity.IdempotencyKeyId;
import com.keyloop.scheduler.exception.ErrorCode;
import com.keyloop.scheduler.exception.IdempotencyKeyReusedException;
import com.keyloop.scheduler.exception.RequestInProgressException;
import com.keyloop.scheduler.model.IdempotencyDecision;
import com.keyloop.scheduler.repository.IdempotencyKeyRepository;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * Makes a retried request safe: the first request with a key does the work, a retry gets the same outcome
 * instead of doing it twice (docs/04 section 4).
 *
 * <p>Each public method is its own short transaction (REQUIRED), except {@link #complete}, which is meant to
 * join the booking transaction so the appointment and its idempotency record commit or roll back together.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
@Service
public class IdempotencyService {

    private static final int CLAIM_ATTEMPTS = 3;

    private final IdempotencyKeyRepository keys;
    private final BookingProperties properties;
    private final Clock clock;

    /**
     * Claims the key for this request, or explains why it cannot.
     *
     * @throws RequestInProgressException     the same request is still being processed by someone else
     * @throws IdempotencyKeyReusedException  the key was used for a different request
     */
    @Transactional
    public IdempotencyDecision begin(long customerId, String key, String requestHash) {
        Instant now = clock.instant();
        Instant staleBefore = now.minus(Duration.ofSeconds(properties.idempotencyInProgressTimeoutSeconds()));
        for (int attempt = 0; attempt < CLAIM_ATTEMPTS; attempt++) {
            keys.deleteReclaimable(customerId, key, now, staleBefore);
            int claimed = keys.claim(customerId, key, requestHash, now,
                    now.plus(Duration.ofHours(properties.idempotencyTtlHours())));
            if (claimed == 1) {
                return new IdempotencyDecision.Proceed();
            }
            // someone else holds the key: look at what they did (it may have vanished meanwhile, hence the loop)
            IdempotencyKeyEntity existing = keys.findById(new IdempotencyKeyId(customerId, key)).orElse(null);
            if (existing == null) {
                continue;
            }
            if (!existing.getRequestHash().equals(requestHash)) {
                throw new IdempotencyKeyReusedException("The idempotency key '" + key
                        + "' was already used for a different request");
            }
            return switch (existing.getStatus()) {
                case IN_PROGRESS -> throw new RequestInProgressException(
                        "A request with the idempotency key '" + key + "' is still being processed");
                case COMPLETED -> existing.getAppointmentId() != null
                        ? new IdempotencyDecision.ReplaySuccess(existing.getAppointmentId())
                        : new IdempotencyDecision.ReplayFailure(ErrorCode.valueOf(existing.getFailureCode()),
                                existing.getFailureDetail());
            };
        }
        throw new RequestInProgressException("The idempotency key '" + key + "' is changing hands; retry shortly");
    }

    /**
     * Marks the key as finished by a successful booking. Joins the caller's transaction. If the claim was taken
     * over meanwhile (this request ran so long that it was declared abandoned), this fails and the caller's
     * transaction rolls back, so a slow request can never create a second appointment for the same key.
     */
    @Transactional
    public void complete(long customerId, String key, UUID appointmentId) {
        if (keys.complete(customerId, key, appointmentId) != 1) {
            throw new IllegalStateException("The idempotency claim for key '" + key + "' was lost");
        }
    }

    /** Records a business failure (for example no slot left), so a retry gets the same answer. */
    @Transactional
    public void fail(long customerId, String key, ErrorCode code, String detail) {
        keys.fail(customerId, key, code.name(), detail);
    }

    /** Gives the key up after an error that is not a stored outcome, so the client can retry with it. */
    @Transactional
    public void release(long customerId, String key) {
        keys.release(customerId, key);
    }
}
