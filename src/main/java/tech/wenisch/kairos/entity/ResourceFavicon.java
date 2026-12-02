package tech.wenisch.kairos.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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

/** Cached favicon of an HTTPS resource. A row without content records an unsuccessful attempt. */
@Entity
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResourceFavicon {

    public static final int MAX_BYTES = 256 * 1024;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "resource_id", nullable = false, unique = true)
    @OnDelete(action = OnDeleteAction.CASCADE)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private MonitoredResource resource;

    /** Resource target the icon was fetched for. */
    @Column(columnDefinition = "TEXT")
    private String target;

    @Column(length = MAX_BYTES)
    @ToString.Exclude
    private byte[] content;

    @Column(length = 64)
    private String contentType;

    @Column(nullable = false)
    private LocalDateTime attemptedAt;

    private LocalDateTime fetchedAt;
}
