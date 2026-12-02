package tech.wenisch.kairos.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceCertificate;
import tech.wenisch.kairos.entity.ResourceCertificate.ExpiryStage;
import tech.wenisch.kairos.repository.ResourceCertificateRepository;

import java.security.PublicKey;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/** Stores the server certificate seen by HTTPS checks and triggers expiry notifications. */
@Service
@RequiredArgsConstructor
@Slf4j
public class CertificateInspectionService {

    public static final int EXPIRY_WARNING_DAYS = 30;

    private static final int SAN_DNS = 2;
    private static final int SAN_IP = 7;

    private static final Map<String, String> EXTENDED_KEY_USAGES = Map.of(
            "1.3.6.1.5.5.7.3.1", "TLS server authentication",
            "1.3.6.1.5.5.7.3.2", "TLS client authentication",
            "1.3.6.1.5.5.7.3.3", "Code signing",
            "1.3.6.1.5.5.7.3.4", "Email protection",
            "1.3.6.1.5.5.7.3.8", "Time stamping",
            "1.3.6.1.5.5.7.3.9", "OCSP signing");

    private final ResourceCertificateRepository repository;
    private final NotificationDispatchService notificationDispatchService;
    private final ApplicationTimeService applicationTimeService;

    public Optional<ResourceCertificate> findByResourceId(Long resourceId) {
        return repository.findByResourceId(resourceId);
    }

    /** Removes the stored certificate, e.g. when the target is no longer HTTPS. */
    public void clear(MonitoredResource resource) {
        repository.deleteByResourceId(resource.getId());
    }

    /**
     * Creates or updates the stored certificate of a resource and sends at most one notification per
     * certificate and expiry stage.
     */
    public void record(MonitoredResource resource, String host, X509Certificate certificate,
                       Boolean verified, String verificationError) {
        ResourceCertificate entry = repository.findByResourceId(resource.getId())
                .orElseGet(() -> ResourceCertificate.builder().build());
        String sha256 = TrustedCertificateService.fingerprint(certificate);
        if (!Objects.equals(sha256, entry.getSha256())) {
            entry.setNotifiedStage(ExpiryStage.NONE);
        }

        entry.setResource(resource);
        entry.setHost(host);
        entry.setSubject(certificate.getSubjectX500Principal().getName());
        entry.setIssuer(certificate.getIssuerX500Principal().getName());
        entry.setSubjectAltNames(subjectAltNames(certificate));
        entry.setKeyUsage(extendedKeyUsage(certificate));
        entry.setSerialNumber(certificate.getSerialNumber().toString(16).toUpperCase());
        entry.setSignatureAlgorithm(certificate.getSigAlgName());
        entry.setPublicKey(describe(certificate.getPublicKey()));
        entry.setSha256(sha256);
        entry.setNotBefore(toUtc(certificate.getNotBefore()));
        entry.setNotAfter(toUtc(certificate.getNotAfter()));
        entry.setCapturedAt(applicationTimeService.now());
        entry.setVerified(verified);
        entry.setVerificationError(verificationError);

        ExpiryStage stage = expiryStage(entry);
        boolean notify = stage.compareTo(entry.getNotifiedStage()) > 0;
        if (notify) {
            entry.setNotifiedStage(stage);
        }
        repository.save(entry);

        if (notify) {
            notificationDispatchService.dispatchCertificateExpiry(resource.getId(), entry);
        }
    }

    public ExpiryStage expiryStage(ResourceCertificate certificate) {
        LocalDateTime now = applicationTimeService.now();
        if (certificate.getNotAfter().isBefore(now)) {
            return ExpiryStage.EXPIRED;
        }
        return certificate.getNotAfter().isBefore(now.plusDays(EXPIRY_WARNING_DAYS))
                ? ExpiryStage.EXPIRING
                : ExpiryStage.NONE;
    }

    public long daysRemaining(ResourceCertificate certificate) {
        return Duration.between(applicationTimeService.now(), certificate.getNotAfter()).toDays();
    }

    public boolean isNotYetValid(ResourceCertificate certificate) {
        return certificate.getNotBefore().isAfter(applicationTimeService.now());
    }

    private static LocalDateTime toUtc(Date date) {
        return LocalDateTime.ofInstant(date.toInstant(), ZoneOffset.UTC);
    }

    private static String subjectAltNames(X509Certificate certificate) {
        try {
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            if (names == null) {
                return null;
            }
            String joined = names.stream()
                    .filter(name -> (Integer) name.get(0) == SAN_DNS || (Integer) name.get(0) == SAN_IP)
                    .map(name -> String.valueOf(name.get(1)))
                    .collect(Collectors.joining(", "));
            return joined.isEmpty() ? null : joined;
        } catch (CertificateParsingException ex) {
            log.debug("Unable to read subject alternative names: {}", ex.getMessage());
            return null;
        }
    }

    private static String extendedKeyUsage(X509Certificate certificate) {
        try {
            List<String> usages = certificate.getExtendedKeyUsage();
            if (usages == null || usages.isEmpty()) {
                return null;
            }
            return usages.stream()
                    .map(oid -> EXTENDED_KEY_USAGES.getOrDefault(oid, oid))
                    .collect(Collectors.joining(", "));
        } catch (CertificateParsingException ex) {
            log.debug("Unable to read extended key usage: {}", ex.getMessage());
            return null;
        }
    }

    private static String describe(PublicKey key) {
        if (key instanceof RSAPublicKey rsa) {
            return "RSA " + rsa.getModulus().bitLength();
        }
        if (key instanceof ECPublicKey ec) {
            return "EC " + ec.getParams().getOrder().bitLength();
        }
        return key.getAlgorithm();
    }
}
