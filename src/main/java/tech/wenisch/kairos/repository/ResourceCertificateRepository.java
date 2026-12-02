package tech.wenisch.kairos.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tech.wenisch.kairos.entity.ResourceCertificate;

import java.util.Optional;

@Repository
public interface ResourceCertificateRepository extends JpaRepository<ResourceCertificate, Long> {

    Optional<ResourceCertificate> findByResourceId(Long resourceId);

    @Transactional
    void deleteByResourceId(Long resourceId);
}
