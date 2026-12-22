package com.keyloop.scheduler.entity;

import java.io.Serializable;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Composite primary key: keys are scoped per customer, so two customers can use the same string. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class IdempotencyKeyId implements Serializable {

    private Long customerId;
    private String idempotencyKey;
}
