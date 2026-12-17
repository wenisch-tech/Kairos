package tech.wenisch.kairos.repository;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface MonitoredResourceRepository extends JpaRepository<MonitoredResource, Long> {
    /**
     * Every active resource of every type. This used to list the types explicitly, which silently
     * left out TCP and would have left out each type added later.
     */
    @Query("""
            select distinct r from MonitoredResource r
            left join fetch r.groups g
            where r.active = true
            order by r.displayOrder asc
            """)
    List<MonitoredResource> findAllActiveForLanding();

    @Query("""
            select distinct r from MonitoredResource r
            left join fetch r.groups g
            order by r.displayOrder asc
            """)
    List<MonitoredResource> findAllForAdmin();

    /**
     * Records a heartbeat without touching other columns. Returns the number of matching resources.
     * Paused (inactive) resources still accept it, so a job that reports to a paused monitor does not fail.
     */
    @Modifying
    @Transactional
    @Query("update MonitoredResource r set r.lastHeartbeatAt = :at where r.heartbeatToken = :token")
    int recordHeartbeat(@Param("token") String token, @Param("at") java.time.LocalDateTime at);

    List<MonitoredResource> findByActiveTrue();
    List<MonitoredResource> findByResourceTypeAndActiveTrue(ResourceType resourceType);
    List<MonitoredResource> findByResourceType(ResourceType resourceType);
    List<MonitoredResource> findByActiveTrueAndCheckIntervalSecondsNotNull();
    List<MonitoredResource> findByGroups_Id(Long groupId);
    List<MonitoredResource> findByGroups_IdAndResourceType(Long groupId, ResourceType resourceType);
}
