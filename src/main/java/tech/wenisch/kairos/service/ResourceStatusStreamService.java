package tech.wenisch.kairos.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tech.wenisch.kairos.dto.ResourceStatusUpdateDTO;
import tech.wenisch.kairos.ha.ClusterEventBus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroupVisibility;
import tools.jackson.databind.json.JsonMapper;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class ResourceStatusStreamService {

    private final ResourceService resourceService;
    private final OutageService outageService;
    private final ApplicationTimeService applicationTimeService;
    /** Hands events to every replica (high availability) or straight back to this one. */
    private final ClusterEventBus eventBus;
    private final ResourceGroupService resourceGroupService;
    /** Each connected browser, mapped to whether it is signed in. */
    private final Map<SseEmitter, Boolean> emitters = new ConcurrentHashMap<>();
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @PostConstruct
    void listenForClusterEvents() {
        eventBus.subscribe(this::broadcastLocally);
    }

    /** Pushes one event to the browsers connected to this replica that may see its resource. */
    private void broadcastLocally(String eventName, Object payload) {
        if (emitters.isEmpty()) {
            return;
        }
        ResourceGroupVisibility visibility;
        try {
            Long resourceId = resourceIdOf(payload);
            if (resourceId == null) {
                return;
            }
            visibility = resourceGroupService.resourceVisibility(resourceId);
        } catch (RuntimeException ex) {
            log.debug("Not sending '{}': resource visibility is unknown: {}", eventName, ex.getMessage());
            return;
        }
        emitters.forEach((emitter, authenticated) -> {
            if (visibility == ResourceGroupVisibility.PUBLIC
                    || (visibility == ResourceGroupVisibility.AUTHENTICATED && authenticated)) {
                safelySend(emitter, eventName, payload);
            }
        });
    }

    /** Local events carry objects; events relayed by another replica arrive as JSON text. */
    private Long resourceIdOf(Object payload) {
        if (payload instanceof ResourceStatusUpdateDTO update) {
            return update.resourceId();
        }
        if (payload instanceof Map<?, ?> map) {
            return map.get("resourceId") instanceof Number id ? id.longValue() : null;
        }
        if (payload instanceof String json) {
            var id = jsonMapper.readTree(json).path("resourceId");
            return id.isNumber() ? id.asLong() : null;
        }
        return null;
    }

    public SseEmitter subscribe(boolean authenticated) {
        SseEmitter emitter = new SseEmitter(0L);
        emitters.put(emitter, authenticated);

        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(ex -> emitters.remove(emitter));

        sendEvent(emitter, "connected", Map.of("status", "ok"));
        return emitter;
    }

    public void publishResourceUpdate(MonitoredResource resource) {
        String activeOutageSince = outageService.findActiveOutage(resource)
            .map(o -> applicationTimeService.formatIsoUtc(o.getStartDate()))
            .orElse(null);
        ResourceStatusUpdateDTO update = buildUpdate(resource, 24, activeOutageSince);
        eventBus.publish("resource-update", update);
    }

    public void publishResourceChecking(MonitoredResource resource) {
        Map<String, Long> payload = Map.of("resourceId", resource.getId());
        eventBus.publish("resource-checking", payload);
    }

    public List<ResourceStatusUpdateDTO> getSnapshot() {
        return buildSnapshot(24);
    }

    public List<ResourceStatusUpdateDTO> getSnapshot(int hours) {
        return buildSnapshot(hours);
    }

    public List<ResourceStatusUpdateDTO> getSnapshot(int hours, boolean includeTimeline) {
        return buildSnapshot(hours, includeTimeline);
    }

    public Optional<ResourceStatusUpdateDTO> getSnapshotForResource(Long resourceId, int hours) {
        return resourceService.findById(resourceId)
            .map(resource -> {
                String activeOutageSince = outageService.findActiveOutage(resource)
                    .map(o -> applicationTimeService.formatIsoUtc(o.getStartDate()))
                    .orElse(null);
                return buildUpdate(resource, hours, activeOutageSince);
            });
    }

    public List<ResourceStatusUpdateDTO> getSnapshotForMinutes(long minutes, boolean includeTimeline, boolean authenticated) {
        Map<Long, String> outageMap = outageService.findAllActiveSinceByResourceId();
        return resourceService.findAllActive().stream()
            .filter(resource -> resourceGroupService.isVisible(resource, authenticated))
            .map(resource -> buildUpdateForMinutes(resource, minutes, outageMap.get(resource.getId()), includeTimeline))
            .toList();
    }

    public Optional<ResourceStatusUpdateDTO> getSnapshotForResourceMinutes(Long resourceId, long minutes, boolean includeTimeline) {
        return resourceService.findById(resourceId)
            .map(resource -> {
                String activeOutageSince = outageService.findActiveOutage(resource)
                    .map(o -> applicationTimeService.formatIsoUtc(o.getStartDate()))
                    .orElse(null);
                return buildUpdateForMinutes(resource, minutes, activeOutageSince, includeTimeline);
            });
    }

    public Optional<ResourceStatusUpdateDTO> getSnapshotForResource(Long resourceId, int hours, boolean includeTimeline) {
        return resourceService.findById(resourceId)
            .map(resource -> {
                String activeOutageSince = outageService.findActiveOutage(resource)
                    .map(o -> applicationTimeService.formatIsoUtc(o.getStartDate()))
                    .orElse(null);
                return buildUpdate(resource, hours, activeOutageSince, includeTimeline);
            });
    }

    private List<ResourceStatusUpdateDTO> buildSnapshot() {
        return buildSnapshot(24);
    }

    private List<ResourceStatusUpdateDTO> buildSnapshot(int hours) {
        Map<Long, String> outageMap = outageService.findAllActiveSinceByResourceId();
        return resourceService.findAllActive().stream()
            .map(resource -> buildUpdate(resource, hours, outageMap.get(resource.getId())))
            .toList();
    }

    private List<ResourceStatusUpdateDTO> buildSnapshot(int hours, boolean includeTimeline) {
        Map<Long, String> outageMap = outageService.findAllActiveSinceByResourceId();
        return resourceService.findAllActive().stream()
            .map(resource -> buildUpdate(resource, hours, outageMap.get(resource.getId()), includeTimeline))
            .toList();
    }

    private ResourceStatusUpdateDTO buildUpdate(MonitoredResource resource) {
        return buildUpdate(resource, 24, null);
    }

    private ResourceStatusUpdateDTO buildUpdate(MonitoredResource resource, int hours) {
        return buildUpdate(resource, hours, null);
        }

    private ResourceStatusUpdateDTO buildUpdate(MonitoredResource resource, int hours, String activeOutageSince) {
        return buildUpdate(resource, hours, activeOutageSince, true);
    }

    private ResourceStatusUpdateDTO buildUpdate(MonitoredResource resource, int hours, String activeOutageSince, boolean includeTimeline) {
        return buildUpdateForMinutes(resource, hours * 60L, activeOutageSince, includeTimeline);
    }

    private ResourceStatusUpdateDTO buildUpdateForMinutes(MonitoredResource resource, long minutes, String activeOutageSince, boolean includeTimeline) {
        if (!includeTimeline) {
            return new ResourceStatusUpdateDTO(
                resource.getId(),
                resourceService.getCurrentStatus(resource),
                Collections.emptyList(),
                0.0,
                activeOutageSince
            );
        }

        ResourceService.TimelineData timelineData = resourceService.getTimelineDataForMinutes(resource, minutes);
        return new ResourceStatusUpdateDTO(
            resource.getId(),
            resourceService.getCurrentStatus(resource),
            timelineData.timelineBlocks(),
            timelineData.uptimePercentage(),
            activeOutageSince
        );
    }

    private void sendEvent(SseEmitter emitter, String eventName, Object payload) {
        try {
            emitter.send(SseEmitter.event().name(eventName).data(payload));
        } catch (Throwable ex) {
            emitters.remove(emitter);
            if (isClientDisconnect(ex)) {
                log.trace("Removed SSE emitter after client disconnect on '{}': {}", eventName, ex.getMessage());
            } else {
                log.debug("Removed stale SSE emitter after send failure on '{}': {}", eventName, ex.getMessage());
            }
        }
    }

    private void safelySend(SseEmitter emitter, String eventName, Object payload) {
        try {
            sendEvent(emitter, eventName, payload);
        } catch (Throwable ex) {
            emitters.remove(emitter);
            if (isClientDisconnect(ex)) {
                log.trace("Suppressed SSE disconnect while broadcasting '{}': {}", eventName, ex.getMessage());
            } else {
                log.debug("Suppressed SSE send error while broadcasting '{}': {}", eventName, ex.getMessage());
            }
        }
    }

    private boolean isClientDisconnect(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String normalized = message.toLowerCase(Locale.ROOT);
                if (normalized.contains("broken pipe")
                        || normalized.contains("connection reset")
                        || normalized.contains("connection abort")
                        || normalized.contains("forcibly closed")
                        || normalized.contains("softwaregesteuert")
                        || normalized.contains("abgebrochen")) {
                    return true;
                }
            }

            String className = current.getClass().getName();
            if ("org.apache.catalina.connector.ClientAbortException".equals(className)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
