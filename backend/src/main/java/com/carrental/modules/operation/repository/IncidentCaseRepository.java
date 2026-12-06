package com.carrental.modules.operation.repository;

import com.carrental.modules.operation.entity.IncidentCase;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

public interface IncidentCaseRepository extends JpaRepository<IncidentCase, String> {
    @Query("select c from IncidentCase c where c.noticeNumber is not null and c.bookingId in (select b.id from Booking b where b.userId=:userId) order by c.reportedAt desc, c.id")
    java.util.List<IncidentCase> findNoticesForUser(@Param("userId") String userId);
    @Query("select c from IncidentCase c where c.claimDueDate is not null and c.bookingId in (select b.id from Booking b where b.userId=:userId) order by c.reportedAt desc, c.id")
    java.util.List<IncidentCase> findClaimsForUser(@Param("userId") String userId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from IncidentCase e where e.id = :id")
    java.util.Optional<IncidentCase> lock(@Param("id") String id);
}
