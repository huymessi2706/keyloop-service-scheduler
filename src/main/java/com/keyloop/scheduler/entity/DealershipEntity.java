package com.keyloop.scheduler.entity;

import java.util.HashMap;
import java.util.Map;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.Table;

/** A dealership and its weekly opening schedule (ISO day of week, 1 = Monday, to the hours of that day). */
@Entity
@Table(name = "dealership")
public class DealershipEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(name = "time_zone", nullable = false)
    private String timeZone;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "dealership_working_hours", joinColumns = @JoinColumn(name = "dealership_id"))
    @MapKeyColumn(name = "day_of_week")
    private Map<Short, WorkingHoursEmbeddable> workingHours = new HashMap<>();

    protected DealershipEntity() {
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getTimeZone() {
        return timeZone;
    }

    public Map<Short, WorkingHoursEmbeddable> getWorkingHours() {
        return workingHours;
    }
}
