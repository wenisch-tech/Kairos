package tech.wenisch.kairos.entity;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

@Entity
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MonitoredResource {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;

    @Enumerated(EnumType.STRING)
    private ResourceType resourceType;

    private String target;

    @JsonProperty("skipTLS")
    @JsonAlias("skipTls")
    private boolean skipTls;

    @Column(name = "recursive_enabled", nullable = false)
    @Builder.Default
    private boolean recursive = false;

    @Builder.Default
    private boolean active = true;

    /** Overrides the check interval of the resource type. Null uses the type's interval. */
    private Integer checkIntervalSeconds;

    /** Overrides the request/connect timeout (HTTP and TCP checks). Null uses the default. */
    private Integer timeoutSeconds;

    /** Consecutive failed checks before an outage opens. Null uses the setting of the resource type. */
    private Integer outageThreshold;

    /** Consecutive successful checks before an outage closes. Null uses the setting of the resource type. */
    private Integer recoveryThreshold;

    // --- DNS check options ---

    /** A, AAAA or ANY (default). */
    @Column(length = 8)
    private String dnsRecordType;

    /** Comma-separated addresses that must all be among the resolved ones. Blank only requires resolution. */
    @Column(length = 1000)
    private String dnsExpectedValue;

    // --- Heartbeat (push) options ---

    /** Secret in the push URL. Never serialized; shown only to admins. */
    @JsonIgnore
    @ToString.Exclude
    @Column(length = 64)
    private String heartbeatToken;

    /** Expected time between heartbeats. Null means 300 s. */
    private Integer heartbeatIntervalSeconds;

    /** Extra time allowed after the interval before the resource counts as down. Null means 60 s. */
    private Integer heartbeatGraceSeconds;

    private LocalDateTime lastHeartbeatAt;

    // --- HTTP check options. Defaults reproduce the previous behaviour: GET, 2xx is up, no body check. ---

    /** HTTP method; null or blank means GET. */
    @Column(length = 16)
    private String httpMethod;

    /** Accepted status codes, e.g. "200-299,301". Null or blank means 200-299. */
    @Column(length = 255)
    private String expectedStatusCodes;

    /** Text (or regular expression) that must appear in the response body. Null or blank disables the check. */
    @Column(length = 1000)
    private String bodyKeyword;

    @Column(name = "body_keyword_regex", nullable = false)
    @Builder.Default
    private boolean bodyKeywordRegex = false;

    /** When true the check fails if the keyword IS found. */
    @Column(name = "invert_keyword", nullable = false)
    @Builder.Default
    private boolean invertKeyword = false;

    /** Extra request headers, one "Name: value" per line. */
    /** May carry credentials, so it is accepted from JSON but never written back to it. */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(columnDefinition = "TEXT")
    private String requestHeaders;

    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @Column(columnDefinition = "TEXT")
    private String requestBody;

    @Column(name = "follow_redirects", nullable = false)
    @Builder.Default
    private boolean followRedirects = true;

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "resource_group_resource",
        joinColumns = @JoinColumn(name = "resource_id"),
        inverseJoinColumns = @JoinColumn(name = "resource_group_id")
    )
    @Builder.Default
    private Set<ResourceGroup> groups = new HashSet<>();

    @Builder.Default
    private int displayOrder = 0;

    private LocalDateTime createdAt;
}
