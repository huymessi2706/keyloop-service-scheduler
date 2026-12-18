package com.keyloop.scheduler.repository;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.keyloop.scheduler.entity.IdempotencyKeyEntity;
import com.keyloop.scheduler.entity.IdempotencyKeyId;

/**
 * Every write is a single atomic statement, which is what makes the idempotency check safe under concurrency.
 * The methods are meant to be called from a service transaction.
 */
public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKeyEntity, IdempotencyKeyId> {

    /** Takes the key if nobody has it. Returns 1 when this caller now owns it, 0 when a row already exists. */
    @Modifying
    @Query(value = """
            INSERT INTO idempotency_key (customer_id, idempotency_key, request_hash, status, created_at, expires_at)
            VALUES (:customerId, :key, :hash, 'IN_PROGRESS', :createdAt, :expiresAt)
            ON CONFLICT (customer_id, idempotency_key) DO NOTHING""", nativeQuery = true)
    int claim(@Param("customerId") long customerId, @Param("key") String key, @Param("hash") String hash,
              @Param("createdAt") Instant createdAt, @Param("expiresAt") Instant expiresAt);

    /** Frees a key that may be taken again: its record expired, or its owner never finished (crashed). */
    @Modifying
    @Query("""
            delete from IdempotencyKeyEntity k
            where k.customerId = :customerId and k.idempotencyKey = :key
              and (k.expiresAt < :now
                   or (k.status = com.keyloop.scheduler.model.IdempotencyStatus.IN_PROGRESS
                       and k.createdAt < :staleBefore))""")
    int deleteReclaimable(@Param("customerId") long customerId, @Param("key") String key,
                          @Param("now") Instant now, @Param("staleBefore") Instant staleBefore);

    @Modifying
    @Query("""
            update IdempotencyKeyEntity k
            set k.status = com.keyloop.scheduler.model.IdempotencyStatus.COMPLETED, k.appointmentId = :appointmentId
            where k.customerId = :customerId and k.idempotencyKey = :key
              and k.status = com.keyloop.scheduler.model.IdempotencyStatus.IN_PROGRESS""")
    int complete(@Param("customerId") long customerId, @Param("key") String key,
                 @Param("appointmentId") UUID appointmentId);

    @Modifying
    @Query("""
            update IdempotencyKeyEntity k
            set k.status = com.keyloop.scheduler.model.IdempotencyStatus.COMPLETED,
                k.failureCode = :failureCode, k.failureDetail = :failureDetail
            where k.customerId = :customerId and k.idempotencyKey = :key
              and k.status = com.keyloop.scheduler.model.IdempotencyStatus.IN_PROGRESS""")
    int fail(@Param("customerId") long customerId, @Param("key") String key,
             @Param("failureCode") String failureCode, @Param("failureDetail") String failureDetail);

    /** Gives the key up so the client can retry (the request failed for a reason that is not a stored outcome). */
    @Modifying
    @Query("""
            delete from IdempotencyKeyEntity k
            where k.customerId = :customerId and k.idempotencyKey = :key
              and k.status = com.keyloop.scheduler.model.IdempotencyStatus.IN_PROGRESS""")
    int release(@Param("customerId") long customerId, @Param("key") String key);
}
