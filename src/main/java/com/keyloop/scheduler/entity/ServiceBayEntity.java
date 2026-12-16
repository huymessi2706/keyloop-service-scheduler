package com.keyloop.scheduler.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "service_bay")
public class ServiceBayEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "dealership_id", nullable = false)
    private Long dealershipId;

    @Column(name = "bay_type_id", nullable = false)
    private Long bayTypeId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private boolean active;

    protected ServiceBayEntity() {
    }

    public Long getId() {
        return id;
    }

    public Long getDealershipId() {
        return dealershipId;
    }

    public Long getBayTypeId() {
        return bayTypeId;
    }

    public String getName() {
        return name;
    }

    public boolean isActive() {
        return active;
    }
}
