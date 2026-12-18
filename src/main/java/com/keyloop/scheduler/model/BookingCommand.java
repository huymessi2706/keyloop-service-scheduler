package com.keyloop.scheduler.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/** A request to book one appointment, independent of how it arrived. */
public record BookingCommand(long customerId, long vehicleId, long dealershipId, long serviceTypeId,
                             Instant startAt) {

    /**
     * SHA-256 of the request's meaning. Two requests that ask for the same thing hash equally, even when their
     * start times are written with different offsets, so a retry is recognised and a different request is not.
     */
    public String requestHash() {
        String canonical = customerId + "|" + vehicleId + "|" + dealershipId + "|" + serviceTypeId + "|" + startAt;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available on the JVM", e);
        }
    }
}
