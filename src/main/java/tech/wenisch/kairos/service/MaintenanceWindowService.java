package tech.wenisch.kairos.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MaintenanceRecurrence;
import tech.wenisch.kairos.entity.MaintenanceWindow;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationScopeType;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.repository.MaintenanceWindowRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;

@Service
@RequiredArgsConstructor
@Slf4j
public class MaintenanceWindowService {

    /** Error code stored on check results recorded instead of a real check. */
    public static final String MAINTENANCE_ERROR_CODE = "MAINTENANCE";

    private final MaintenanceWindowRepository windowRepository;
    private final ResourceGroupRepository resourceGroupRepository;
    private final MonitoredResourceRepository resourceRepository;
    private final CheckResultRepository checkResultRepository;
    private final ApplicationTimeService applicationTimeService;
    private final MetricsService metricsService;
    private final ResourceStatusStreamService resourceStatusStreamService;

    public List<MaintenanceWindow> findAll() {
        return windowRepository.findAllByOrderByStartAtDesc();
    }

    public Optional<MaintenanceWindow> findById(Long id) {
        return windowRepository.findById(id);
    }

    @Transactional
    public MaintenanceWindow save(MaintenanceWindow window, List<Long> groupIds, List<Long> resourceIds) {
        validate(window);
        Set<ResourceGroup> groups = new HashSet<>();
        Set<MonitoredResource> resources = new HashSet<>();
        if (window.getScopeType() == NotificationScopeType.SCOPED) {
            if (groupIds != null) {
                groups.addAll(resourceGroupRepository.findAllById(groupIds));
            }
            if (resourceIds != null) {
                resources.addAll(resourceRepository.findAllById(resourceIds));
            }
        }
        window.setScopedGroups(groups);
        window.setScopedResources(resources);
        return windowRepository.save(window);
    }

    public void delete(Long id) {
        windowRepository.deleteById(id);
    }

    /** The first active window covering this resource right now, if any. */
    @Transactional(readOnly = true)
    public Optional<MaintenanceWindow> findActiveFor(MonitoredResource resource) {
        if (resource == null || resource.getId() == null) {
            return Optional.empty();
        }
        LocalDateTime now = applicationTimeService.now();
        ZoneId zone = null;
        MonitoredResource managed = null;
        for (MaintenanceWindow window : windowRepository.findByActiveTrue()) {
            if (zone == null) {
                zone = applicationTimeService.zoneId();
            }
            if (!isOngoing(window, now, zone)) {
                continue;
            }
            if (window.getScopeType() != NotificationScopeType.SCOPED) {
                return Optional.of(window);
            }
            if (managed == null) {
                // The caller's resource may be detached, so read its groups through a managed copy.
                managed = resourceRepository.findById(resource.getId()).orElse(resource);
            }
            if (covers(window, managed)) {
                return Optional.of(window);
            }
        }
        return Optional.empty();
    }

    /** Windows that are ongoing right now, for the public status page. */
    @Transactional(readOnly = true)
    public List<MaintenanceWindow> findOngoing() {
        LocalDateTime now = applicationTimeService.now();
        ZoneId zone = applicationTimeService.zoneId();
        return windowRepository.findByActiveTrue().stream().filter(w -> isOngoing(w, now, zone)).toList();
    }

    /**
     * Ongoing windows a visitor should hear about: those for all resources, and those covering at
     * least one resource the visitor can see. Windows for hidden groups stay private.
     */
    @Transactional(readOnly = true)
    public List<MaintenanceWindow> findOngoingAffecting(java.util.Collection<MonitoredResource> visibleResources) {
        return findOngoing().stream()
                .filter(w -> w.getScopeType() != NotificationScopeType.SCOPED
                        || visibleResources.stream().anyMatch(r -> covers(w, r)))
                .toList();
    }

    /** Stores a placeholder result so the resource shows "maintenance" instead of a stale status. */
    @Transactional
    public CheckResult recordMaintenanceCheck(MonitoredResource resource, MaintenanceWindow window) {
        CheckResult saved = checkResultRepository.save(CheckResult.builder()
                .resource(resource)
                .status(CheckStatus.UNKNOWN)
                .checkedAt(applicationTimeService.now())
                .message("In maintenance: " + window.getName())
                .errorCode(MAINTENANCE_ERROR_CODE)
                .build());
        metricsService.recordCheckResult(saved);
        resourceStatusStreamService.publishResourceUpdate(resource);
        return saved;
    }

    private boolean covers(MaintenanceWindow window, MonitoredResource resource) {
        if (window.getScopedResources().stream().anyMatch(r -> r.getId().equals(resource.getId()))) {
            return true;
        }
        Set<Long> groupIds = new HashSet<>();
        window.getScopedGroups().forEach(g -> groupIds.add(g.getId()));
        // A scoped group also covers resources in its subgroups.
        return resource.getGroups().stream()
                .anyMatch(g -> g.getSelfAndAncestorIds().stream().anyMatch(groupIds::contains));
    }

    private void validate(MaintenanceWindow window) {
        if (window.getName() == null || window.getName().isBlank()) {
            throw new IllegalArgumentException("A name is required.");
        }
        if (window.getStartAt() == null || window.getEndAt() == null) {
            throw new IllegalArgumentException("Start and end are required.");
        }
        if (!window.getEndAt().isAfter(window.getStartAt())) {
            throw new IllegalArgumentException("The end must be after the start.");
        }
        Duration length = Duration.between(window.getStartAt(), window.getEndAt());
        if (window.getRecurrence() == MaintenanceRecurrence.DAILY && length.compareTo(Duration.ofDays(1)) >= 0) {
            throw new IllegalArgumentException("A daily window must be shorter than 24 hours.");
        }
        if (window.getRecurrence() == MaintenanceRecurrence.WEEKLY && length.compareTo(Duration.ofDays(7)) >= 0) {
            throw new IllegalArgumentException("A weekly window must be shorter than 7 days.");
        }
    }

    /**
     * Whether {@code nowUtc} falls inside an occurrence of the window. Recurrence is computed in
     * {@code zone}, so a daily 02:00 window stays at 02:00 local time across daylight saving changes.
     */
    static boolean isOngoing(MaintenanceWindow window, LocalDateTime nowUtc, ZoneId zone) {
        if (window.getStartAt() == null || window.getEndAt() == null) {
            return false;
        }
        MaintenanceRecurrence recurrence = window.getRecurrence() == null
                ? MaintenanceRecurrence.NONE : window.getRecurrence();
        if (recurrence == MaintenanceRecurrence.NONE) {
            return !nowUtc.isBefore(window.getStartAt()) && nowUtc.isBefore(window.getEndAt());
        }
        LocalDateTime now = toLocal(nowUtc, zone);
        LocalDateTime start = toLocal(window.getStartAt(), zone);
        if (now.isBefore(start)) {
            return false;
        }
        Duration length = Duration.between(window.getStartAt(), window.getEndAt());
        long periodDays = recurrence == MaintenanceRecurrence.DAILY ? 1 : 7;
        long periods = ChronoUnit.DAYS.between(start, now) / periodDays;
        // Whole elapsed periods only, so an occurrence that began before midnight is still found.
        LocalDateTime occurrenceStart = start.plusDays(periods * periodDays);
        return !now.isBefore(occurrenceStart) && now.isBefore(occurrenceStart.plus(length));
    }

    private static LocalDateTime toLocal(LocalDateTime utc, ZoneId zone) {
        return utc.atZone(ZoneOffset.UTC).withZoneSameInstant(zone).toLocalDateTime();
    }
}
