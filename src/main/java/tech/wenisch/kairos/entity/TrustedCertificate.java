package tech.wenisch.kairos.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** A user-supplied CA certificate that is trusted for outbound TLS connections. */
@Entity
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TrustedCertificate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(length = 1000)
    private String subject;

    @Column(length = 1000)
    private String issuer;

    @Column(name = "fingerprint_sha256", nullable = false, unique = true, length = 95)
    private String fingerprintSha256;

    private LocalDateTime notBefore;

    private LocalDateTime notAfter;

    @Lob
    @Column(nullable = false)
    private String pem;

    @Column(nullable = false)
    private LocalDateTime createdAt;
}
