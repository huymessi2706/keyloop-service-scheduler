package com.keyloop.scheduler.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.keyloop.scheduler.entity.ServiceTypeEntity;

public interface ServiceTypeRepository extends JpaRepository<ServiceTypeEntity, Long> {
}
