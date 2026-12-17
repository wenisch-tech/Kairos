package tech.wenisch.kairos.entity;

import java.time.LocalDateTime;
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
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * A period in which checks of the covered resources are suppressed: no probe is sent, no outage
 * opens and no notification fires. Times are stored in UTC like all other timestamps.
 */
@Entity
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = {"scopedGroups", "scopedResources"})
public class MaintenanceWindow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(length = 1000)
    private String description;

    /** Start of the first (or only) occurrence. */
    @Column(nullable = false)
    private LocalDateTime startAt;

    /** End of the first (or only) occurrence. Defines the duration of recurring windows. */
    @Column(nullable = false)
    private LocalDateTime endAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    @Builder.Default
    private MaintenanceRecurrence recurrence = MaintenanceRecurrence.NONE;

    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;

    /** Same meaning as {@link NotificationScopeType}: ALL or SCOPED to groups/resources. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    @Builder.Default
    private NotificationScopeType scopeType = NotificationScopeType.ALL;

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "maintenance_window_group",
        joinColumns = @JoinColumn(name = "window_id"),
        inverseJoinColumns = @JoinColumn(name = "group_id")
    )
    @Builder.Default
    private Set<ResourceGroup> scopedGroups = new HashSet<>();

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
        name = "maintenance_window_resource",
        joinColumns = @JoinColumn(name = "window_id"),
        inverseJoinColumns = @JoinColumn(name = "resource_id")
    )
    @Builder.Default
    private Set<MonitoredResource> scopedResources = new HashSet<>();
}
