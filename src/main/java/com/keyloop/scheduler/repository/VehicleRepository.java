package com.keyloop.scheduler.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.keyloop.scheduler.entity.VehicleEntity;

public interface VehicleRepository extends JpaRepository<VehicleEntity, Long> {
}
