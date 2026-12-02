package tech.wenisch.kairos.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import tech.wenisch.kairos.entity.ResourceFavicon;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface ResourceFaviconRepository extends JpaRepository<ResourceFavicon, Long> {

    Optional<ResourceFavicon> findByResourceId(Long resourceId);

    /** Icons that still belong to the current target, without loading their bytes. */
    @Query("select f.resource.id as resourceId, f.fetchedAt as fetchedAt from ResourceFavicon f "
            + "where f.content is not null and f.target = f.resource.target")
    List<Version> findVersions();

    interface Version {
        Long getResourceId();

        LocalDateTime getFetchedAt();
    }
}
