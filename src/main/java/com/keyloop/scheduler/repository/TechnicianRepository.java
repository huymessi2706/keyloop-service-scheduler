package com.keyloop.scheduler.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.keyloop.scheduler.entity.TechnicianEntity;

public interface TechnicianRepository extends JpaRepository<TechnicianEntity, Long> {

    /** Ids of active technicians of a dealership who are qualified for a service type (A3). */
    @Query("""
            select t.id from TechnicianEntity t join t.qualifiedFor s
            where t.dealershipId = :dealershipId and t.active = true and s.id = :serviceTypeId
            order by t.id""")
    List<Long> findQualifiedIds(@Param("dealershipId") long dealershipId, @Param("serviceTypeId") long serviceTypeId);
}
