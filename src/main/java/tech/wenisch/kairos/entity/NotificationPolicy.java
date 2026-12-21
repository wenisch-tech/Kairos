package tech.wenisch.kairos.entity;

import java.util.HashSet;
import java.util.Set;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class NotificationPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 255)
    private String name;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "provider_id", nullable = false)
    private NotificationProvider provider;

    @Column(nullable = false)
    @Builder.Default
    private boolean notifyOnOutageStarted = false;

    @Column(nullable = false)
    @Builder.Default
    private boolean notifyOnOutageEnded = false;

    @Column(nullable = false)
    @Builder.Default
    private boolean notifyOnCertificateExpiring = false;

    /**
     * Flap damping: an outage is reported only after it has lasted this long. If the resource
     * recovers sooner nothing is sent, neither for the start nor for the recovery. 0 disables it.
     */
    @Column(nullable = false)
    @Builder.Default
    private int startDelaySeconds = 0;

    /** Outages that start inside the quiet period are reported after it ends, if they are still ongoing. */
    @Column(nullable = false)
    @Builder.Default
    private boolean quietHoursEnabled = false;

    /** Quiet period in the configured display time zone. May span midnight. */
    private java.time.LocalTime quietStart;

    private java.time.LocalTime quietEnd;

    /**
     * Policies that can hold a start notification back need to remember what they sent, so the
     * recovery message is only sent for outages that were actually reported.
     */
    /** Whether the resource is in scope: all resources, or listed directly, or in a listed group (or one of its subgroups). */
    public boolean covers(MonitoredResource resource) {
        if (scopeType == NotificationScopeType.ALL) {
            return true;
        }
        if (scopedResources.contains(resource)) {
            return true;
        }
        java.util.Set<Long> groupIds = new java.util.HashSet<>();
        scopedGroups.forEach(g -> groupIds.add(g.getId()));
        return resource.getGroups().stream()
                .anyMatch(g -> g.getSelfAndAncestorIds().stream().anyMatch(groupIds::contains));
    }

    public boolean tracksStarts() {
        return startDelaySeconds > 0 || (quietHoursEnabled && quietStart != null && quietEnd != null);
    }

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    @Builder.Default
    private NotificationScopeType scopeType = NotificationScopeType.ALL;

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "notification_policy_group",
        joinColumns = @JoinColumn(name = "policy_id"),
        inverseJoinColumns = @JoinColumn(name = "group_id")
    )
    @Builder.Default
    private Set<ResourceGroup> scopedGroups = new HashSet<>();

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "notification_policy_resource",
        joinColumns = @JoinColumn(name = "policy_id"),
        inverseJoinColumns = @JoinColumn(name = "resource_id")
    )
    @Builder.Default
    private Set<MonitoredResource> scopedResources = new HashSet<>();
}
