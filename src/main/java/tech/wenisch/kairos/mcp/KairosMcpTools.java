package tech.wenisch.kairos.mcp;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.Page;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tech.wenisch.kairos.entity.Announcement;
import tech.wenisch.kairos.entity.AnnouncementKind;
import tech.wenisch.kairos.entity.ApiKeyPermission;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.service.AnnouncementService;
import tech.wenisch.kairos.service.ApplicationTimeService;
import tech.wenisch.kairos.service.CheckAuditService;
import tech.wenisch.kairos.service.CheckExecutorService;
import tech.wenisch.kairos.service.InstantCheckService;
import tech.wenisch.kairos.service.OutageService;
import tech.wenisch.kairos.service.ResourceGroupService;
import tech.wenisch.kairos.service.ResourceService;

/**
 * MCP tool definitions for Kairos. Each {@code @Tool}-annotated method is exposed
 * as an MCP tool that AI assistants can call.
 * <p>
 * The read tools show what the REST API shows a signed-in caller: resources in hidden groups are
 * left out, and asking for one by id gives the same answer as asking for one that does not exist.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class KairosMcpTools {

    private final ResourceService resourceService;
    private final CheckResultRepository checkResultRepository;
    private final AnnouncementService announcementService;
    private final OutageService outageService;
    private final CheckAuditService checkAuditService;
    private final CheckExecutorService checkExecutorService;
    private final InstantCheckService instantCheckService;
    private final ApplicationTimeService applicationTimeService;
    private final ResourceGroupService resourceGroupService;

    @Tool(description = "List all active monitored resources with their current status. "
            + "Returns id, name, type (HTTP or DOCKER), target URL/image, and current check status "
            + "(AVAILABLE, NOT_AVAILABLE, or UNKNOWN) along with the last checked timestamp.")
    public List<Map<String, Object>> listResources() {
        requireReadAccess();
        return resourceService.findAllActive().stream()
                .filter(this::isVisible)
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", r.getId());
                    m.put("name", r.getName());
                    m.put("type", r.getResourceType() != null ? r.getResourceType().name() : null);
                    m.put("target", r.getTarget());
                    m.put("active", r.isActive());
                    checkResultRepository.findTopByResourceOrderByCheckedAtDesc(r).ifPresent(cr -> {
                        m.put("currentStatus", cr.getStatus() != null ? cr.getStatus().name() : "UNKNOWN");
                        m.put("lastCheckedAt", isoUtc(cr.getCheckedAt()));
                        m.put("lastMessage", cr.getMessage());
                    });
                    return m;
                })
                .toList();
    }

    @Tool(description = "Get details and current status of a specific monitored resource by its numeric ID. "
            + "Returns resource metadata (name, type, target, createdAt), current check status, "
            + "last check message, error code, and latency in milliseconds.")
    public Map<String, Object> getResource(
            @ToolParam(description = "The numeric ID of the resource") Long id) {
        requireReadAccess();
        Optional<MonitoredResource> opt = findVisible(id);
        if (opt.isEmpty()) {
            return Map.of("error", "Resource not found with id: " + id);
        }
        MonitoredResource r = opt.get();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("name", r.getName());
        m.put("type", r.getResourceType() != null ? r.getResourceType().name() : null);
        m.put("target", r.getTarget());
        m.put("active", r.isActive());
        m.put("createdAt", isoUtc(r.getCreatedAt()));
        checkResultRepository.findTopByResourceOrderByCheckedAtDesc(r).ifPresent(cr -> {
            m.put("currentStatus", cr.getStatus() != null ? cr.getStatus().name() : "UNKNOWN");
            m.put("lastCheckedAt", isoUtc(cr.getCheckedAt()));
            m.put("lastMessage", cr.getMessage());
            m.put("lastErrorCode", cr.getErrorCode());
            m.put("latencyMs", cr.getLatencyMs());
        });
        return m;
    }

    @Tool(description = "Trigger an immediate health check for a monitored resource by its numeric ID. "
            + "The check runs asynchronously in the background. "
            + "Use getCheckHistory to see the result after a moment.")
    @Transactional
    public Map<String, Object> triggerCheck(
            @ToolParam(description = "The numeric ID of the resource to check immediately") Long resourceId) {
        requirePermission(ApiKeyPermission.CHECK_EXECUTE);
        boolean submitted = checkExecutorService.runImmediateCheck(resourceId, "MCP");
        if (submitted) {
            return Map.of(
                    "status", "submitted",
                    "resourceId", resourceId,
                    "message", "Check submitted successfully. Use getCheckHistory to see the result.");
        } else {
            return Map.of(
                    "status", "failed",
                    "resourceId", resourceId,
                    "message", "Could not submit check — resource may not exist, be inactive, or the queue is full.");
        }
    }

    @Tool(description = "Get the check history for a monitored resource (most recent first), with pagination and an "
            + "optional status filter. Use page (0-based, default 0) and pageSize (default 50, max 200) to page "
            + "through older entries. Use status to only return entries matching AVAILABLE, NOT_AVAILABLE, or UNKNOWN.")
    public Map<String, Object> getCheckHistory(
            @ToolParam(description = "The numeric ID of the resource") Long resourceId,
            @ToolParam(description = "0-based page number (default 0)", required = false) Integer page,
            @ToolParam(description = "Number of entries per page, max 200 (default 50)", required = false) Integer pageSize,
            @ToolParam(description = "Optional status filter: AVAILABLE, NOT_AVAILABLE, or UNKNOWN", required = false) String status) {
        requireReadAccess();
        Optional<MonitoredResource> opt = findVisible(resourceId);
        if (opt.isEmpty()) {
            return Map.of("error", "Resource not found with id: " + resourceId);
        }
        CheckStatus statusFilter = null;
        if (status != null && !status.isBlank()) {
            try {
                statusFilter = CheckStatus.valueOf(status.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return Map.of("error", "Invalid status '" + status + "'. Must be AVAILABLE, NOT_AVAILABLE, or UNKNOWN.");
            }
        }
        int pageNumber = page != null && page >= 0 ? page : 0;
        int size = Math.min(Math.max(pageSize != null ? pageSize : 50, 1), 200);

        Page<CheckResult> resultPage = resourceService.getHistoryPage(resourceId, pageNumber, size, statusFilter, null, null);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("resourceId", resourceId);
        response.put("page", resultPage.getNumber());
        response.put("pageSize", resultPage.getSize());
        response.put("totalElements", resultPage.getTotalElements());
        response.put("totalPages", resultPage.getTotalPages());
        response.put("entries", resultPage.getContent().stream()
                .map(cr -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("status", cr.getStatus() != null ? cr.getStatus().name() : "UNKNOWN");
                    m.put("checkedAt", isoUtc(cr.getCheckedAt()));
                    m.put("message", cr.getMessage());
                    m.put("errorCode", cr.getErrorCode());
                    m.put("latencyMs", cr.getLatencyMs());
                    return m;
                })
                .toList());
        return response;
    }

    @Tool(description = "List all currently active announcements displayed to users. "
            + "Returns id, kind (INFORMATION/WARNING/PROBLEM), HTML content, active flag, "
            + "and optional expiry timestamp.")
    public List<Map<String, Object>> listAnnouncements() {
        requireReadAccess();
        return announcementService.findAllActiveForPublicView().stream()
                .map(a -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", a.getId());
                    m.put("kind", a.getKind() != null ? a.getKind().name() : null);
                    m.put("content", a.getContent());
                    m.put("active", a.isActive());
                    m.put("activeUntil", isoUtc(a.getActiveUntil()));
                    m.put("createdAt", isoUtc(a.getCreatedAt()));
                    return m;
                })
                .toList();
    }

    @Tool(description = "List outages across all monitored resources. "
            + "Pass activeOnly=true to see only ongoing outages, or false for all outages. "
            + "Each entry includes id, resourceId, resourceName, startDate, endDate, and active flag.")
    public List<Map<String, Object>> listOutages(
            @ToolParam(description = "If true, return only currently active (ongoing) outages; if false, return all") boolean activeOnly) {
        requireReadAccess();
        return outageService.findAllForApi().stream()
                .filter(o -> !activeOnly || o.isActive())
                .filter(o -> o.getResource() == null || isVisible(o.getResource()))
                .map(o -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", o.getId());
                    m.put("active", o.isActive());
                    m.put("startDate", isoUtc(o.getStartDate()));
                    m.put("endDate", isoUtc(o.getEndDate()));
                    if (o.getResource() != null) {
                        m.put("resourceId", o.getResource().getId());
                        m.put("resourceName", o.getResource().getName());
                    }
                    return m;
                })
                .toList();
    }

    @Tool(description = "Get the in-memory check audit log showing the last 200 checks across all resources. "
            + "Each entry includes timestamp, kind (Scheduled / Check Now / Instant Check), "
            + "resource name, target, who triggered it, and the result (AVAILABLE/NOT_AVAILABLE/UNKNOWN).")
    public List<Map<String, Object>> getCheckAuditLog() {
        // Names who ran which check, which the web UI only shows to administrators.
        requirePermission(ApiKeyPermission.STATUS_READ);
        Map<Long, Boolean> visibleById = new HashMap<>();
        return checkAuditService.getEntries().stream()
                // An entry with a name but no id predates the id and cannot be attributed, so it is left out.
                .filter(e -> e.resourceId() == null
                        ? e.resourceName() == null
                        : visibleById.computeIfAbsent(e.resourceId(), id -> findVisible(id).isPresent()))
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("timestamp", isoUtc(e.timestamp()));
                    m.put("kind", e.kind());
                    m.put("resourceName", e.resourceName());
                    m.put("target", e.target());
                    m.put("triggeredBy", e.triggeredBy());
                    m.put("result", e.result());
                    return m;
                })
                .toList();
    }

    @Tool(description = "Run an ad-hoc instant check against a URL, Docker image reference, or TCP host:port without "
            + "adding it to the monitored resources. Returns status (AVAILABLE/NOT_AVAILABLE) and message. "
            + "Instant checks must be enabled in Admin → General Settings.")
    public Map<String, Object> runInstantCheck(
            @ToolParam(description = "The URL (for HTTP), Docker image reference (for DOCKER), or host:port (for TCP) to check") String target,
            @ToolParam(description = "Resource type to use: HTTP, DOCKER, or TCP") String resourceType,
            @ToolParam(description = "Skip TLS certificate and hostname verification (default true)", required = false) Boolean skipTls) {
        requirePermission(ApiKeyPermission.CHECK_EXECUTE);
        boolean skip = skipTls == null || skipTls;
        ResourceType type;
        try {
            type = ResourceType.valueOf(resourceType.toUpperCase());
        } catch (IllegalArgumentException e) {
            return Map.of("error", "Invalid resourceType '" + resourceType + "'. Must be HTTP, DOCKER, or TCP.");
        }
        if (!instantCheckService.isTargetAllowed(target)) {
            return Map.of("error", "Target does not match allowed domain rules.", "target", target, "status", "ERROR");
        }
        try {
            tech.wenisch.kairos.dto.InstantCheckExecutionResult result =
                    instantCheckService.runInstantCheck(type, target, skip, false);
            String statusName = result.status() != null ? result.status().name() : "UNKNOWN";
            checkAuditService.recordInstantCheck(target, "MCP", statusName);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("target", target);
            m.put("skipTls", skip);
            m.put("status", statusName);
            m.put("message", result.message());
            m.put("errorCode", result.errorCode());
            m.put("latencyMs", result.latencyMs());
            return m;
        } catch (Exception e) {
            log.warn("MCP instant check failed for target {}: {}", target, e.getMessage());
            return Map.of("error", e.getMessage(), "target", target, "status", "ERROR");
        }
    }

    @Tool(description = "Add a new monitored resource. "
            + "resourceType must be HTTP (for URLs), DOCKER (for container image references), or TCP (for host:port endpoints). "
            + "Returns the created resource including its assigned numeric ID.")
    @Transactional
    public Map<String, Object> createResource(
            @ToolParam(description = "Display name for the resource") String name,
            @ToolParam(description = "Resource type: HTTP, DOCKER, or TCP") String resourceType,
            @ToolParam(description = "Target URL (HTTP), Docker image reference (DOCKER), or host:port (TCP)") String target,
            @ToolParam(description = "Skip TLS certificate verification (default true)", required = false) Boolean skipTls) {
        requirePermission(ApiKeyPermission.RESOURCE_MANAGE);
        ResourceType type;
        try {
            type = ResourceType.valueOf(resourceType.toUpperCase());
        } catch (IllegalArgumentException e) {
            return Map.of("error", "Invalid resourceType '" + resourceType + "'. Must be HTTP, DOCKER, or TCP.");
        }
        MonitoredResource resource = MonitoredResource.builder()
                .name(name)
                .resourceType(type)
                .target(target)
                .skipTls(skipTls == null || skipTls)
                .active(true)
                .createdAt(applicationTimeService.now())
                .build();
        MonitoredResource saved = resourceService.save(resource);
        checkExecutorService.runImmediateCheck(saved.getId(), "MCP");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", saved.getId());
        m.put("name", saved.getName());
        m.put("type", saved.getResourceType().name());
        m.put("target", saved.getTarget());
        m.put("active", saved.isActive());
        m.put("createdAt", isoUtc(saved.getCreatedAt()));
        m.put("message", "Resource created and initial check submitted.");
        return m;
    }

    @Tool(description = "Permanently delete a monitored resource and all its check history by ID. "
            + "This action cannot be undone.")
    @Transactional
    public Map<String, Object> deleteResource(
            @ToolParam(description = "The numeric ID of the resource to delete") Long id) {
        requirePermission(ApiKeyPermission.RESOURCE_MANAGE);
        if (resourceService.findById(id).isEmpty()) {
            return Map.of("error", "Resource not found with id: " + id);
        }
        resourceService.delete(id);
        return Map.of("status", "deleted", "resourceId", id);
    }

    @Tool(description = "Create a new announcement that is displayed to users on the status page. "
            + "kind must be INFORMATION, WARNING, or PROBLEM. "
            + "content is an HTML string. "
            + "activeUntil is an optional ISO-8601 datetime string (e.g. 2026-06-01T08:00:00) after which the announcement auto-deactivates; pass null to keep it active indefinitely.")
    @Transactional
    public Map<String, Object> createAnnouncement(
            @ToolParam(description = "Announcement kind: INFORMATION, WARNING, or PROBLEM") String kind,
            @ToolParam(description = "HTML content of the announcement") String content,
            @ToolParam(description = "Optional ISO-8601 expiry datetime, or null for no expiry") String activeUntil) {
        requirePermission(ApiKeyPermission.ANNOUNCEMENT_MANAGE);
        AnnouncementKind announcementKind;
        try {
            announcementKind = AnnouncementKind.valueOf(kind.toUpperCase());
        } catch (IllegalArgumentException e) {
            return Map.of("error", "Invalid kind '" + kind + "'. Must be INFORMATION, WARNING, or PROBLEM.");
        }
        LocalDateTime until = null;
        if (activeUntil != null && !activeUntil.isBlank() && !activeUntil.equalsIgnoreCase("null")) {
            try {
                until = applicationTimeService.parseDisplayDateTime(activeUntil);
            } catch (Exception e) {
                return Map.of("error", "Invalid activeUntil format. Use ISO-8601 datetime, e.g. 2026-06-01T08:00:00");
            }
        }
        Announcement announcement = Announcement.builder()
                .kind(announcementKind)
                .content(content)
                .active(true)
                .activeUntil(until)
                .createdBy("MCP")
                .build();
        Announcement saved = announcementService.save(announcement);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", saved.getId());
        m.put("kind", saved.getKind().name());
        m.put("content", saved.getContent());
        m.put("active", saved.isActive());
        m.put("activeUntil", isoUtc(saved.getActiveUntil()));
        m.put("createdAt", isoUtc(saved.getCreatedAt()));
        return m;
    }

    @Tool(description = "Permanently delete an announcement by its numeric ID.")
    @Transactional
    public Map<String, Object> deleteAnnouncement(
            @ToolParam(description = "The numeric ID of the announcement to delete") Long id) {
        requirePermission(ApiKeyPermission.ANNOUNCEMENT_MANAGE);
        if (announcementService.findById(id).isEmpty()) {
            return Map.of("error", "Announcement not found with id: " + id);
        }
        announcementService.delete(id);
        return Map.of("status", "deleted", "announcementId", id);
    }

    private String isoUtc(LocalDateTime timestamp) {
        return timestamp == null ? null : applicationTimeService.formatIsoUtc(timestamp);
    }

    private boolean isVisible(MonitoredResource resource) {
        // Every caller that gets this far is authenticated.
        return resourceGroupService.isVisible(resource, true);
    }

    private Optional<MonitoredResource> findVisible(Long id) {
        return resourceService.findById(id).filter(this::isVisible);
    }

    /** Reading follows the REST API: any signed-in person, or an API key with STATUS_READ. */
    private void requireReadAccess() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean allowed = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)
                && (authentication.getAuthorities().stream()
                        .noneMatch(authority -> "ROLE_API_KEY".equals(authority.getAuthority()))
                    || authentication.getAuthorities().stream()
                        .anyMatch(authority -> ApiKeyPermission.STATUS_READ.authority().equals(authority.getAuthority())));
        if (!allowed) {
            throw new AccessDeniedException("Requires a signed-in user or an API key with permission STATUS_READ");
        }
    }

    /**
     * Guards the tools that change something: an API key needs the matching permission, a signed-in person
     * needs the administrator role. Fails closed when there is no authentication at all.
     */
    private void requirePermission(ApiKeyPermission permission) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean allowed = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority())
                        || permission.authority().equals(authority.getAuthority()));
        if (!allowed) {
            throw new AccessDeniedException("Requires an administrator session or an API key with permission " + permission.name());
        }
    }
}
