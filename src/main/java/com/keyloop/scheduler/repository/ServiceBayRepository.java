package com.keyloop.scheduler.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.keyloop.scheduler.entity.ServiceBayEntity;

public interface ServiceBayRepository extends JpaRepository<ServiceBayEntity, Long> {

    /** Ids only: availability never needs the bay rows themselves. */
    @Query("""
            select b.id from ServiceBayEntity b
            where b.dealershipId = :dealershipId and b.bayTypeId = :bayTypeId and b.active = true
            order by b.id""")
    List<Long> findActiveIds(@Param("dealershipId") long dealershipId, @Param("bayTypeId") long bayTypeId);
}
