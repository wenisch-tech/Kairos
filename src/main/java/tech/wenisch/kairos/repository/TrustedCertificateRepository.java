package tech.wenisch.kairos.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import tech.wenisch.kairos.entity.TrustedCertificate;

import java.util.List;

public interface TrustedCertificateRepository extends JpaRepository<TrustedCertificate, Long> {
    boolean existsByFingerprintSha256(String fingerprintSha256);

    List<TrustedCertificate> findAllByOrderByNameAsc();
}
