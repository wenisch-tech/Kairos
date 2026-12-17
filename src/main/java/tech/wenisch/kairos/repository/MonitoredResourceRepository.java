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
    @Query("""
            select distinct r from MonitoredResource r
            left join fetch r.groups g
            where r.active = true
                and r.resourceType in (
                    tech.wenisch.kairos.entity.ResourceType.HTTP,
                    tech.wenisch.kairos.entity.ResourceType.DOCKER,
                    tech.wenisch.kairos.entity.ResourceType.PING,
                    tech.wenisch.kairos.entity.ResourceType.DNS,
                    tech.wenisch.kairos.entity.ResourceType.HEARTBEAT,
                    tech.wenisch.kairos.entity.ResourceType.LITELLM_MODEL
                )
            order by r.displayOrder asc
            """)
    List<MonitoredResource> findAllActiveForLanding();

    @Query("""
            select distinct r from MonitoredResource r
            left join fetch r.groups g
            order by r.displayOrder asc
            """)
    List<MonitoredResource> findAllForAdmin();

    /** Records a heartbeat without touching other columns. Returns the number of matching active resources. */
    @Modifying
    @Transactional
    @Query("update MonitoredResource r set r.lastHeartbeatAt = :at where r.heartbeatToken = :token and r.active = true")
    int recordHeartbeat(@Param("token") String token, @Param("at") java.time.LocalDateTime at);

    List<MonitoredResource> findByActiveTrue();
    List<MonitoredResource> findByResourceTypeAndActiveTrue(ResourceType resourceType);
    List<MonitoredResource> findByResourceType(ResourceType resourceType);
    List<MonitoredResource> findByActiveTrueAndCheckIntervalSecondsNotNull();
    List<MonitoredResource> findByGroups_Id(Long groupId);
    List<MonitoredResource> findByGroups_IdAndResourceType(Long groupId, ResourceType resourceType);
}
