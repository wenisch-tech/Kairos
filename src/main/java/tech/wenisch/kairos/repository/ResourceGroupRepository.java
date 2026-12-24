package tech.wenisch.kairos.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import tech.wenisch.kairos.entity.ResourceGroup;

import java.util.List;

@Repository
public interface ResourceGroupRepository extends JpaRepository<ResourceGroup, Long> {
    List<ResourceGroup> findAllByOrderByDisplayOrderAscNameAsc();
    List<ResourceGroup> findByParent_Id(Long parentId);
    /** Names are only unique per parent, so several groups may share a name; the oldest one wins. */
    java.util.Optional<ResourceGroup> findFirstByNameIgnoreCaseOrderByIdAsc(String name);
    java.util.Optional<ResourceGroup> findFirstByParent_IdAndNameIgnoreCaseOrderByIdAsc(Long parentId, String name);
    java.util.Optional<ResourceGroup> findFirstByParentIsNullAndNameIgnoreCaseOrderByIdAsc(String name);

    default java.util.Optional<ResourceGroup> findByNameIgnoreCase(String name) {
        return findFirstByNameIgnoreCaseOrderByIdAsc(name);
    }
}
