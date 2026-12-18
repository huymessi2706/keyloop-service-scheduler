package com.keyloop.scheduler.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import com.keyloop.scheduler.entity.CustomerEntity;

public interface CustomerRepository extends JpaRepository<CustomerEntity, Long> {
}
