package com.keyloop.scheduler.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.keyloop.scheduler.entity.DealershipEntity;

public interface DealershipRepository extends JpaRepository<DealershipEntity, Long> {

    /** Loads the dealership together with its weekly schedule in one query (no lazy load later). */
    @Query("select d from DealershipEntity d left join fetch d.workingHours where d.id = :id")
    Optional<DealershipEntity> findWithSchedule(@Param("id") long id);
}
