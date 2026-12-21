package tech.wenisch.kairos.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.dto.LatencySampleDTO;
import tech.wenisch.kairos.dto.TimelineBlockDTO;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.OutageRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

@Service
@RequiredArgsConstructor
public class ResourceService {

    private static final Comparator<MonitoredResource> RESOURCE_ORDER =
            Comparator.comparingInt(MonitoredResource::getDisplayOrder)
                    .thenComparing(MonitoredResource::getName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER));

    private final MonitoredResourceRepository resourceRepository;
    private final CheckResultRepository checkResultRepository;
    private final OutageRepository outageRepository;
    private final ResourceGroupRepository resourceGroupRepository;
    private final ResourceTypeConfigRepository resourceTypeConfigRepository;
    private final MetricsService metricsService;
    private final ApplicationTimeService applicationTimeService;

    public List<MonitoredResource> findAllActive() {
        return sortResources(resourceRepository.findAllActiveForLanding());
    }

    public List<MonitoredResource> findAll() {
        return sortResources(resourceRepository.findAllForAdmin());
    }

    public Optional<MonitoredResource> findById(Long id) {
        return resourceRepository.findById(id);
    }

    private List<MonitoredResource> sortResources(List<MonitoredResource> resources) {
        return resources.stream()
                .sorted(RESOURCE_ORDER)
                .toList();
    }

    public MonitoredResource save(MonitoredResource resource) {
        if (resource.getCreatedAt() == null) {
            resource.setCreatedAt(applicationTimeService.now());
        }
        if (resource.getResourceType() == tech.wenisch.kairos.entity.ResourceType.HEARTBEAT) {
            // The push URL secret is generated, never typed in. The target is only a label.
            if (resource.getHeartbeatToken() == null || resource.getHeartbeatToken().isBlank()) {
                resource.setHeartbeatToken(HeartbeatService.newToken());
            }
            if (resource.getTarget() == null || resource.getTarget().isBlank()) {
                resource.setTarget("heartbeat:" + java.util.UUID.randomUUID());
            }
        }
        MonitoredResource saved = resourceRepository.save(resource);
        metricsService.registerOrUpdateResource(saved);
        return saved;
    }

    @Transactional
    public void delete(Long id) {
        boolean deleteOutages = resourceTypeConfigRepository.findAll().stream()
                .anyMatch(c -> c.isDeleteOutagesOnResourceDelete());
        resourceRepository.findById(id).ifPresent(resource -> {
            deleteOrNullifyOutages(resource, deleteOutages);
            checkResultRepository.findByResourceOrderByCheckedAtDesc(resource)
                    .forEach(checkResultRepository::delete);
            metricsService.unregisterResource(resource);
            resourceRepository.delete(resource);
        });
    }

    private void deleteOrNullifyOutages(MonitoredResource resource, boolean deleteOutages) {
        List<tech.wenisch.kairos.entity.Outage> outages = outageRepository.findByResourceOrderByStartDateDesc(resource);
        if (deleteOutages) {
            outageRepository.deleteAll(outages);
        } else {
            LocalDateTime now = applicationTimeService.now();
            outages.forEach(o -> {
                if (o.isActive()) {
                    o.setActive(false);
                    if (o.getEndDate() == null) {
                        o.setEndDate(now);
                    }
                }
                o.setResource(null);
            });
            outageRepository.saveAll(outages);
        }
    }

    public List<CheckResult> getHistory(Long resourceId, int limit) {
        return resourceRepository.findById(resourceId)
                .map(resource -> checkResultRepository.findByResourceOrderByCheckedAtDesc(
                        resource, PageRequest.of(0, limit)).getContent())
                .orElse(Collections.emptyList());
    }

        public Page<CheckResult> getHistoryPage(
            Long resourceId,
            int page,
            int size,
            CheckStatus status,
            String errorCode,
            String message
        ) {
        PageRequest pageable = PageRequest.of(page, size);
        return resourceRepository.findById(resourceId)
            .map(resource -> checkResultRepository.findHistoryFiltered(
                resource,
                status,
                normalizeFilter(errorCode),
                normalizeFilter(message),
                pageable
            ))
            .orElseGet(() -> new PageImpl<>(Collections.emptyList(), pageable, 0));
        }

    public List<CheckResult> getFullHistory(Long resourceId) {
        return resourceRepository.findById(resourceId)
                .map(checkResultRepository::findByResourceOrderByCheckedAtDesc)
                .orElse(Collections.emptyList());
    }

    public double getUptimePercentage(MonitoredResource resource, int hours) {
        LocalDateTime since = applicationTimeService.now().minusHours(hours);
        List<CheckResult> results = checkResultRepository
                .findByResourceAndCheckedAtAfterOrderByCheckedAtAsc(resource, since);
        return computeUptimePercentage(results);
    }

    private double computeUptimePercentage(List<CheckResult> results) {
        if (results.isEmpty()) return 0.0;

        long available = results.stream()
                .filter(r -> r.getStatus() == CheckStatus.AVAILABLE)
                .count();
        long relevant = results.stream()
                .filter(r -> r.getStatus() != CheckStatus.UNKNOWN)
                .count();

        if (relevant == 0) return 0.0;
        return (double) available / relevant * 100.0;
    }

    /** Number of color-coded blocks displayed in the 24-hour timeline visualization (one block ≈ 16 min). */
    private static final int TIMELINE_BUCKETS = 90;

    /** Maximum number of raw check results returned by the latency-samples endpoint. */
    private static final int LATENCY_SAMPLE_MAX = 500;

    /**
     * Returns up to {@value #LATENCY_SAMPLE_MAX} chronological latency samples for the given
     * resource and time window. Results are evenly downsampled when the raw count exceeds the cap.
     */
    public List<LatencySampleDTO> getLatencySamples(MonitoredResource resource, int hours) {
        int safeHours = Math.max(hours, 1);
        LocalDateTime since = applicationTimeService.now().minusHours(safeHours);
        List<CheckResult> all = checkResultRepository
                .findByResourceAndCheckedAtAfterOrderByCheckedAtAsc(resource, since);
        List<CheckResult> withLatency = all.stream()
                .filter(r -> r.getLatencyMs() != null)
                .collect(Collectors.toList());
        List<CheckResult> sampled;
        if (withLatency.size() <= LATENCY_SAMPLE_MAX) {
            sampled = withLatency;
        } else {
            sampled = new ArrayList<>(LATENCY_SAMPLE_MAX);
            double step = (double) withLatency.size() / LATENCY_SAMPLE_MAX;
            for (int i = 0; i < LATENCY_SAMPLE_MAX; i++) {
                sampled.add(withLatency.get((int) (i * step)));
            }
        }
        return sampled.stream()
                .map(r -> new LatencySampleDTO(
                        r.getLatencyMs(),
                        r.getDnsResolutionMs(),
                        r.getConnectMs(),
                        r.getTlsHandshakeMs(),
                        applicationTimeService.format(r.getCheckedAt(), "yyyy-MM-dd HH:mm:ss")))
                .collect(Collectors.toList());
    }

    /**
     * Combined result of a single history query, carrying both the timeline blocks and the
     * uptime percentage so callers avoid issuing the same database query twice.
     */
    public record TimelineData(List<TimelineBlockDTO> timelineBlocks, double uptimePercentage) {}

    public List<TimelineBlockDTO> getTimelineBlocks(MonitoredResource resource) {
        return getTimelineBlocks(resource, 24);
    }

    public List<TimelineBlockDTO> getTimelineBlocks(MonitoredResource resource, int hours) {
        int safeHours = Math.max(hours, 1);
        LocalDateTime start = applicationTimeService.now().minusHours(safeHours);
        List<CheckResult> results = checkResultRepository
                .findByResourceAndCheckedAtAfterOrderByCheckedAtAsc(resource, start);
        return buildTimelineBlocks(results, start, safeHours);
    }

    /**
     * Fetches check results for the given time window exactly once and returns both
     * the timeline blocks and the uptime percentage, eliminating the duplicate query
     * that was present when {@link #getTimelineBlocks} and {@link #getUptimePercentage}
     * were called independently.
     */
    public TimelineData getTimelineData(MonitoredResource resource, int hours) {
        return getTimelineDataForMinutes(resource, Math.max(hours, 1) * 60L);
    }

    /** Same as {@link #getTimelineData} for an arbitrary window; blocks are at least one minute wide. */
    public TimelineData getTimelineDataForMinutes(MonitoredResource resource, long minutes) {
        long safeMinutes = Math.max(minutes, 1);
        LocalDateTime start = applicationTimeService.now().minusMinutes(safeMinutes);
        List<CheckResult> results = checkResultRepository
                .findByResourceAndCheckedAtAfterOrderByCheckedAtAsc(resource, start);
        return new TimelineData(
                buildTimelineBlocksForMinutes(results, start, safeMinutes),
                computeUptimePercentage(results));
    }

    private List<TimelineBlockDTO> buildTimelineBlocks(List<CheckResult> results, LocalDateTime start, int safeHours) {
        return buildTimelineBlocksForMinutes(results, start, (long) safeHours * 60);
    }

    private List<TimelineBlockDTO> buildTimelineBlocksForMinutes(List<CheckResult> results, LocalDateTime start, long totalMinutes) {
        // Short windows get fewer, one-minute blocks instead of many empty sub-minute ones.
        int bucketCount = (int) Math.min(TIMELINE_BUCKETS, Math.max(totalMinutes, 1));
        long totalSeconds = totalMinutes * 60;

        List<TimelineBlockDTO> blocks = new ArrayList<>(bucketCount);
        for (int i = 0; i < bucketCount; i++) {
            LocalDateTime bucketStart = start.plusSeconds(totalSeconds * i / bucketCount);
            LocalDateTime bucketEnd = start.plusSeconds(totalSeconds * (i + 1) / bucketCount);

            CheckResult lastInBucket = null;
            for (CheckResult r : results) {
                if (!r.getCheckedAt().isBefore(bucketStart) && r.getCheckedAt().isBefore(bucketEnd)) {
                    lastInBucket = r;
                }
            }

            String status = lastInBucket == null ? "unknown" : mapStatus(lastInBucket.getStatus());
            LocalDateTime timestamp = lastInBucket == null ? bucketEnd : lastInBucket.getCheckedAt();
            blocks.add(new TimelineBlockDTO(
                    status,
                    timestamp,
                    lastInBucket == null ? null : lastInBucket.getLatencyMs(),
                    lastInBucket == null ? null : lastInBucket.getDnsResolutionMs(),
                    lastInBucket == null ? null : lastInBucket.getConnectMs(),
                    lastInBucket == null ? null : lastInBucket.getTlsHandshakeMs()
            ));
        }
        return blocks;
    }

    private String mapStatus(CheckStatus status) {
        return switch (status) {
            case AVAILABLE -> "available";
            case NOT_AVAILABLE -> "not-available";
            default -> "unknown";
        };
    }

    public String getCurrentStatus(MonitoredResource resource) {
        return checkResultRepository.findTopByResourceOrderByCheckedAtDesc(resource)
                .map(r -> mapStatus(r.getStatus()))
                .orElse("unknown");
    }

    public Optional<CheckResult> getLatestCheckResult(MonitoredResource resource) {
        return checkResultRepository.findTopByResourceOrderByCheckedAtDesc(resource);
    }

    public List<MonitoredResource> findByType(ResourceType type) {
        return resourceRepository.findByResourceTypeAndActiveTrue(type);
    }

    @Transactional
    public int clearGroupAssignment(Long groupId) {
        List<MonitoredResource> resources = resourceRepository.findByGroups_Id(groupId);
        resourceGroupRepository.findById(groupId).ifPresent(group ->
            resources.forEach(resource -> resource.getGroups().remove(group))
        );
        resourceRepository.saveAll(resources);
        return resources.size();
    }

    private String normalizeFilter(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Finds or creates the group for a path like {@code [Production, EU, Databases]}, creating missing
     * ancestors. Segments are matched case-insensitively below the same parent.
     *
     * @return the last group of the path, or {@code null} if the path has no usable segment
     */
    @Transactional
    public ResourceGroup findOrCreateGroupByPath(List<String> segments) {
        ResourceGroup parent = null;
        for (String raw : segments) {
            String name = raw == null ? "" : raw.trim();
            if (name.isEmpty()) {
                continue;
            }
            final ResourceGroup currentParent = parent;
            parent = (currentParent == null
                    ? resourceGroupRepository.findFirstByParentIsNullAndNameIgnoreCaseOrderByIdAsc(name)
                    : resourceGroupRepository.findFirstByParent_IdAndNameIgnoreCaseOrderByIdAsc(currentParent.getId(), name))
                    .orElseGet(() -> resourceGroupRepository.save(ResourceGroup.builder()
                            .name(name)
                            .displayOrder(0)
                            .parent(currentParent)
                            .build()));
        }
        return parent;
    }

    @Transactional
    public ResourceGroup findOrCreateGroupByName(String groupName) {
        return resourceGroupRepository.findByNameIgnoreCase(groupName)
                .orElseGet(() -> resourceGroupRepository.save(ResourceGroup.builder()
                        .name(groupName)
                        .displayOrder(0)
                        .build()));
    }
}
