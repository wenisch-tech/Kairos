package tech.wenisch.kairos.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import tech.wenisch.kairos.entity.OutageNotificationLog;

@Repository
public interface OutageNotificationLogRepository extends JpaRepository<OutageNotificationLog, Long> {
    boolean existsByPolicyIdAndOutageId(Long policyId, Long outageId);

    void deleteByPolicyId(Long policyId);

    @Modifying
    @Query("delete from OutageNotificationLog l where not exists (select 1 from Outage o where o.id = l.outageId)")
    int deleteOrphans();
}
