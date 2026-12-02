package tech.wenisch.kairos.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDateTime;

/** Latest server certificate seen by the HTTP check of a resource. Timestamps are UTC. */
@Entity
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResourceCertificate {

    /** Which expiry notification has already been sent; ordered by severity. */
    public enum ExpiryStage {
        NONE, EXPIRING, EXPIRED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "resource_id", nullable = false, unique = true)
    @OnDelete(action = OnDeleteAction.CASCADE)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private MonitoredResource resource;

    /** Host that presented the certificate (the final host after redirects). */
    private String host;

    @Column(columnDefinition = "TEXT")
    private String subject;

    @Column(columnDefinition = "TEXT")
    private String issuer;

    @Column(columnDefinition = "TEXT")
    private String subjectAltNames;

    @Column(columnDefinition = "TEXT")
    private String keyUsage;

    private String serialNumber;

    private String signatureAlgorithm;

    private String publicKey;

    @Column(length = 95)
    private String sha256;

    private LocalDateTime notBefore;

    private LocalDateTime notAfter;

    @Column(nullable = false)
    private LocalDateTime capturedAt;

    /** True if trusted, false if verification failed, null if verification was skipped. */
    private Boolean verified;

    @Column(columnDefinition = "TEXT")
    private String verificationError;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    @Builder.Default
    private ExpiryStage notifiedStage = ExpiryStage.NONE;
}
