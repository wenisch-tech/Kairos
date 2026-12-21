package tech.wenisch.kairos.controller;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.boot.SpringBootVersion;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriUtils;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.dto.AdminResourceGroupViewModel;
import tech.wenisch.kairos.entity.Announcement;
import tech.wenisch.kairos.entity.AnnouncementKind;
import tech.wenisch.kairos.entity.ApiKeyPermission;
import tech.wenisch.kairos.entity.AppUser;
import tech.wenisch.kairos.entity.AuthType;
import tech.wenisch.kairos.entity.CorsAllowedOrigin;
import tech.wenisch.kairos.entity.DiscoveryServiceAuth;
import tech.wenisch.kairos.entity.DiscoveryServiceType;
import tech.wenisch.kairos.entity.EmbedPolicy;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceDiscovery;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceGroupVisibility;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.entity.ResourceTypeAuth;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.entity.UserRole;
import tech.wenisch.kairos.repository.CorsAllowedOriginRepository;
import tech.wenisch.kairos.repository.DiscoveryServiceAuthRepository;
import tech.wenisch.kairos.repository.ResourceTypeAuthRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;
import tech.wenisch.kairos.service.AnnouncementService;
import tech.wenisch.kairos.service.ApiKeyService;
import tech.wenisch.kairos.service.AvailabilityFormattingService;
import tech.wenisch.kairos.service.DashboardViewService;
import tech.wenisch.kairos.service.LatencyThresholdService;
import tech.wenisch.kairos.service.TrustedCertificateService;
import tech.wenisch.kairos.service.ApplicationTimeService;
import tech.wenisch.kairos.service.ApplicationVersionService;
import tech.wenisch.kairos.service.CheckAuditService;
import tech.wenisch.kairos.service.CheckExecutorService;
import tech.wenisch.kairos.service.CustomHeaderService;
import tech.wenisch.kairos.service.EmbedSettingsService;
import tech.wenisch.kairos.service.OutageService;
import tech.wenisch.kairos.service.ProxySettingsService;
import tech.wenisch.kairos.service.ResourceDiscoveryManagementService;
import tech.wenisch.kairos.service.ResourceExchangeService;
import tech.wenisch.kairos.service.ResourceGroupService;
import tech.wenisch.kairos.service.ResourceService;
import tech.wenisch.kairos.service.UserService;

@Controller
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {

    private final ResourceService resourceService;
    private final UserService userService;
    private final AnnouncementService announcementService;
    private final ApiKeyService apiKeyService;
    private final CheckExecutorService checkExecutorService;
    private final ResourceExchangeService resourceExchangeService;
    private final ResourceGroupService resourceGroupService;
    private final ResourceTypeConfigRepository resourceTypeConfigRepository;
    private final ResourceTypeAuthRepository resourceTypeAuthRepository;
    private final DiscoveryServiceAuthRepository discoveryServiceAuthRepository;
    private final CorsAllowedOriginRepository corsAllowedOriginRepository;
    private final EmbedSettingsService embedSettingsService;
    private final ApplicationVersionService applicationVersionService;
    private final CustomHeaderService customHeaderService;
    private final ProxySettingsService proxySettingsService;
    private final TrustedCertificateService trustedCertificateService;
    private final ResourceDiscoveryManagementService resourceDiscoveryManagementService;
    private final CheckAuditService checkAuditService;
    private final OutageService outageService;
    private final ApplicationTimeService applicationTimeService;
    private final AvailabilityFormattingService availabilityFormattingService;

    @GetMapping
    public String admin() {
        return "redirect:/admin/settings";
    }

    @ModelAttribute("currentRequestUri")
    public String currentRequestUri(HttpServletRequest request) {
        return request != null ? request.getRequestURI() : "";
    }

    @ModelAttribute("appVersion")
    public String appVersion() {
        return applicationVersionService.getVersion();
    }

    @GetMapping("/about")
    public String about(Model model) {
        model.addAttribute("appVersion", applicationVersionService.getVersion());
        model.addAttribute("springBootVersion", SpringBootVersion.getVersion());
        model.addAttribute("javaVersion", System.getProperty("java.version", "unknown"));
        model.addAttribute("buildTimestamp", applicationTimeService.now());
        return "admin/about";
    }

    @GetMapping("/check-history")
    public String checkHistory(Model model) {
        model.addAttribute("entries", checkAuditService.getEntries());
        return "admin/check-history";
    }

    @GetMapping("/custom-headers")
    public String customHeadersPage(Model model) {
        model.addAttribute("settings", customHeaderService.getSettings());
        return "admin/custom-headers";
    }

    @PostMapping("/custom-headers")
    public String saveCustomHeaders(
            @RequestParam(value = "content", defaultValue = "") String content,
            @RequestParam(value = "applyToAdmin", defaultValue = "false") boolean applyToAdmin,
            RedirectAttributes redirectAttributes) {
        customHeaderService.saveSettings(content, applyToAdmin);
        redirectAttributes.addFlashAttribute("successMessage", "Custom header settings saved.");
        return "redirect:/admin/custom-headers";
    }

    @GetMapping("/certificates")
    public String certificates(Model model) {
        model.addAttribute("certificates", trustedCertificateService.list());
        model.addAttribute("now", java.time.LocalDateTime.now());
        model.addAttribute("soon", java.time.LocalDateTime.now().plusDays(30));
        return "admin/certificates";
    }

    @PostMapping("/certificates")
    public String addCertificates(
            @RequestParam(value = "name", defaultValue = "") String name,
            @RequestParam(value = "pem", defaultValue = "") String pem,
            @RequestParam(value = "file", required = false) MultipartFile file,
            RedirectAttributes redirectAttributes) {
        try {
            byte[] data;
            if (file != null && !file.isEmpty()) {
                data = file.getBytes();
            } else {
                data = pem.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            }
            int added = trustedCertificateService.add(name, data);
            redirectAttributes.addFlashAttribute("successMessage",
                    added == 0 ? "Certificate(s) already trusted." : added + " certificate(s) added.");
        } catch (IllegalArgumentException | java.io.IOException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/certificates";
    }

    @PostMapping("/certificates/{id}/delete")
    public String deleteCertificate(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        trustedCertificateService.delete(id);
        redirectAttributes.addFlashAttribute("successMessage", "Certificate removed.");
        return "redirect:/admin/certificates";
    }

    @GetMapping("/proxy-config")
    public String proxyConfig(Model model) {
        model.addAttribute("settings", proxySettingsService.getSettings());
        return "admin/proxy-config";
    }

    @PostMapping("/proxy-config")
    public String saveProxyConfig(
            @RequestParam(value = "proxyEnabled", defaultValue = "false") boolean proxyEnabled,
            @RequestParam(value = "httpProxyEnabled", defaultValue = "false") boolean httpProxyEnabled,
            @RequestParam(value = "httpProxyHost", defaultValue = "") String httpProxyHost,
            @RequestParam(value = "httpProxyPort", defaultValue = "") String httpProxyPort,
            @RequestParam(value = "socksProxyEnabled", defaultValue = "false") boolean socksProxyEnabled,
            @RequestParam(value = "socksProxyHost", defaultValue = "") String socksProxyHost,
            @RequestParam(value = "socksProxyPort", defaultValue = "") String socksProxyPort,
            @RequestParam(value = "proxyUsername", defaultValue = "") String proxyUsername,
            @RequestParam(value = "proxyPassword", defaultValue = "") String proxyPassword,
            @RequestParam(value = "mode", defaultValue = "BLACKLIST") String mode,
            @RequestParam(value = "targetRules", defaultValue = "") String targetRules,
            RedirectAttributes redirectAttributes) {
        proxySettingsService.saveSettings(
                proxyEnabled,
                httpProxyEnabled,
                httpProxyHost,
                httpProxyPort,
                socksProxyEnabled,
                socksProxyHost,
                socksProxyPort,
                proxyUsername,
                proxyPassword,
                mode,
                targetRules
        );
        redirectAttributes.addFlashAttribute("successMessage", "Proxy settings saved.");
        return "redirect:/admin/proxy-config";
    }

    @GetMapping("/settings")
    public String settings(Model model) {
        List<ResourceTypeConfig> configs = resourceTypeConfigRepository.findAll();
        boolean allowPublicAccess = configs.stream().allMatch(ResourceTypeConfig::isAllowPublicAccess);
        boolean allowPublicAdd = configs.stream().anyMatch(ResourceTypeConfig::isAllowPublicAdd);
        boolean allowPublicCheckNow = configs.stream().anyMatch(ResourceTypeConfig::isAllowPublicCheckNow);
        boolean instantCheckEnabled = configs.stream().anyMatch(ResourceTypeConfig::isInstantCheckEnabled);
        boolean instantCheckAllowPublic = configs.stream().anyMatch(ResourceTypeConfig::isInstantCheckAllowPublic);
        boolean instantCheckUseStoredAuth = configs.stream().anyMatch(ResourceTypeConfig::isInstantCheckUseStoredAuth);
        String instantCheckAllowedDomains = configs.stream()
            .map(ResourceTypeConfig::getInstantCheckAllowedDomains)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse("*");
        boolean alwaysDisplayUrl = configs.stream().anyMatch(ResourceTypeConfig::isAlwaysDisplayUrl);
        boolean checkHistoryRetentionEnabled = configs.stream().anyMatch(ResourceTypeConfig::isCheckHistoryRetentionEnabled);
        int checkHistoryRetentionIntervalMinutes = configs.stream()
                .map(ResourceTypeConfig::getCheckHistoryRetentionIntervalMinutes)
                .findFirst()
                .orElse(60);
        int checkHistoryRetentionDays = configs.stream()
                .map(ResourceTypeConfig::getCheckHistoryRetentionDays)
                .findFirst()
                .orElse(31);
        boolean outageRetentionEnabled = configs.stream().anyMatch(ResourceTypeConfig::isOutageRetentionEnabled);
        int outageRetentionIntervalHours = configs.stream()
            .map(ResourceTypeConfig::getOutageRetentionIntervalHours)
            .findFirst()
            .orElse(12);
        int outageRetentionDays = configs.stream()
            .map(ResourceTypeConfig::getOutageRetentionDays)
            .findFirst()
            .orElse(31);
        boolean deleteOutagesOnResourceDelete = configs.stream().anyMatch(ResourceTypeConfig::isDeleteOutagesOnResourceDelete);
        int dashboardAutoGroupThreshold = configs.stream()
            .map(ResourceTypeConfig::getDashboardAutoGroupThreshold)
            .findFirst()
            .orElse(10);
        int availabilityPercentageDecimalPlaces = configs.stream()
            .map(ResourceTypeConfig::getAvailabilityPercentageDecimalPlaces)
            .findFirst()
            .map(availabilityFormattingService::sanitizeDecimalPlaces)
            .orElse(AvailabilityFormattingService.DEFAULT_DECIMAL_PLACES);
        String configuredTimeZone = configs.stream()
            .map(ResourceTypeConfig::getTimeZone)
            .filter(value -> value != null && !value.isBlank())
            .findFirst()
            .orElseGet(applicationTimeService::timeZoneId);
        model.addAttribute("allowPublicAccess", allowPublicAccess);
        model.addAttribute("allowPublicAdd", allowPublicAdd);
        model.addAttribute("allowPublicCheckNow", allowPublicCheckNow);
        model.addAttribute("instantCheckEnabled", instantCheckEnabled);
        model.addAttribute("instantCheckAllowPublic", instantCheckAllowPublic);
        model.addAttribute("instantCheckUseStoredAuth", instantCheckUseStoredAuth);
        model.addAttribute("instantCheckAllowedDomains", instantCheckAllowedDomains);
        model.addAttribute("alwaysDisplayUrl", alwaysDisplayUrl);
        model.addAttribute("checkHistoryRetentionEnabled", checkHistoryRetentionEnabled);
        model.addAttribute("checkHistoryRetentionIntervalMinutes", checkHistoryRetentionIntervalMinutes);
        model.addAttribute("checkHistoryRetentionDays", checkHistoryRetentionDays);
        model.addAttribute("outageRetentionEnabled", outageRetentionEnabled);
        model.addAttribute("outageRetentionIntervalHours", outageRetentionIntervalHours);
        model.addAttribute("outageRetentionDays", outageRetentionDays);
        model.addAttribute("deleteOutagesOnResourceDelete", deleteOutagesOnResourceDelete);
        model.addAttribute("dashboardAutoGroupThreshold", dashboardAutoGroupThreshold);
        ResourceTypeConfig viewConfig = configs.stream().findFirst().orElseGet(() -> ResourceTypeConfig.builder().build());
        List<String> enabledViewIds = DashboardViewService.parseEnabled(viewConfig.getDashboardEnabledViews());
        model.addAttribute("dashboardViewOptions", DashboardViewService.orderedViews(enabledViewIds));
        model.addAttribute("dashboardEnabledViewIds", enabledViewIds);
        model.addAttribute("dashboardDefaultView",
            DashboardViewService.normalizeDefault(viewConfig.getDashboardDefaultView(), enabledViewIds));
        model.addAttribute("availabilityPercentageDecimalPlaces", availabilityPercentageDecimalPlaces);
        ResourceTypeConfig faviconConfig = configs.stream().findFirst().orElseGet(() -> ResourceTypeConfig.builder().build());
        model.addAttribute("faviconEnabled", faviconConfig.isFaviconEnabled());
        model.addAttribute("faviconRefreshIntervalMinutes", faviconConfig.getFaviconRefreshIntervalMinutes());
        model.addAttribute("faviconFollowUrlVisibility", faviconConfig.isFaviconFollowUrlVisibility());
        model.addAttribute("configuredTimeZone", applicationTimeService.normalizeTimeZone(configuredTimeZone));
        model.addAttribute("timeZoneOptions", applicationTimeService.timeZoneOptions());
        model.addAttribute("corsAllowedOrigins", corsAllowedOriginRepository.findAll());
        model.addAttribute("configs", configs);
        return "admin/settings";
    }

    @PostMapping("/settings")
    public String saveSettings(@RequestParam(defaultValue = "false") boolean allowPublicAccess,
                               @RequestParam(defaultValue = "false") boolean allowPublicAdd,
                               @RequestParam(defaultValue = "false") boolean allowPublicCheckNow,
                               @RequestParam(defaultValue = "false") boolean instantCheckEnabled,
                               @RequestParam(defaultValue = "false") boolean instantCheckAllowPublic,
                               @RequestParam(defaultValue = "false") boolean instantCheckUseStoredAuth,
                               @RequestParam(defaultValue = "*") String instantCheckAllowedDomains,
                               @RequestParam(defaultValue = "false") boolean alwaysDisplayUrl,
                               @RequestParam(defaultValue = "false") boolean checkHistoryRetentionEnabled,
                               @RequestParam(defaultValue = "60") int checkHistoryRetentionIntervalMinutes,
                               @RequestParam(defaultValue = "31") int checkHistoryRetentionDays,
                               @RequestParam(defaultValue = "false") boolean outageRetentionEnabled,
                               @RequestParam(defaultValue = "12") int outageRetentionIntervalHours,
                               @RequestParam(defaultValue = "31") int outageRetentionDays,
                               @RequestParam(defaultValue = "false") boolean deleteOutagesOnResourceDelete,
                               @RequestParam(defaultValue = "10") int dashboardAutoGroupThreshold,
                               @RequestParam(defaultValue = "auto") String dashboardDefaultView,
                               @RequestParam(required = false) List<String> dashboardEnabledViews,
                               @RequestParam(defaultValue = "line") String latencyThresholdStyle,
                               @RequestParam(defaultValue = "2") int availabilityPercentageDecimalPlaces,
                               @RequestParam(defaultValue = "") String timeZone,
                               @RequestParam(defaultValue = "false") boolean faviconEnabled,
                               @RequestParam(defaultValue = "60") int faviconRefreshIntervalMinutes,
                               @RequestParam(defaultValue = "false") boolean faviconFollowUrlVisibility,
                               RedirectAttributes redirectAttributes) {
        List<String> enabledViews = DashboardViewService.parseEnabledSelection(dashboardEnabledViews);
        if (enabledViews.isEmpty()) {
            redirectAttributes.addFlashAttribute("errorMessage",
                "Select at least one landing-page view. Nothing was saved.");
            return "redirect:/admin/settings";
        }
        String normalizedDefaultView = dashboardDefaultView == null ? DashboardViewService.AUTO
            : dashboardDefaultView.trim().toLowerCase(java.util.Locale.ROOT);
        if (!DashboardViewService.AUTO.equals(normalizedDefaultView) && !enabledViews.contains(normalizedDefaultView)) {
            redirectAttributes.addFlashAttribute("errorMessage",
                "The default landing-page view must be one of the enabled views (or Automatic). Nothing was saved.");
            return "redirect:/admin/settings";
        }
        int sanitizedRetentionIntervalMinutes = Math.max(1, checkHistoryRetentionIntervalMinutes);
        int sanitizedRetentionDays = Math.max(1, checkHistoryRetentionDays);
        int sanitizedOutageRetentionIntervalHours = Math.max(1, outageRetentionIntervalHours);
        int sanitizedOutageRetentionDays = Math.max(1, outageRetentionDays);
        int sanitizedDashboardAutoGroupThreshold = Math.max(1, dashboardAutoGroupThreshold);
        int sanitizedAvailabilityPercentageDecimalPlaces =
            availabilityFormattingService.sanitizeDecimalPlaces(availabilityPercentageDecimalPlaces);
        String normalizedInstantCheckAllowedDomains =
            (instantCheckAllowedDomains == null || instantCheckAllowedDomains.trim().isEmpty())
                ? "*"
                : instantCheckAllowedDomains.trim();
        String normalizedTimeZone = applicationTimeService.normalizeTimeZone(timeZone);
        List<ResourceTypeConfig> configs = resourceTypeConfigRepository.findAll();
        for (ResourceTypeConfig config : configs) {
            config.setAllowPublicAccess(allowPublicAccess);
            config.setAllowPublicAdd(allowPublicAdd);
            config.setAllowPublicCheckNow(allowPublicCheckNow);
            config.setInstantCheckEnabled(instantCheckEnabled);
            config.setInstantCheckAllowPublic(instantCheckAllowPublic);
            config.setInstantCheckUseStoredAuth(instantCheckUseStoredAuth);
            config.setInstantCheckAllowedDomains(normalizedInstantCheckAllowedDomains);
            config.setAlwaysDisplayUrl(alwaysDisplayUrl);
            config.setCheckHistoryRetentionEnabled(checkHistoryRetentionEnabled);
            config.setCheckHistoryRetentionIntervalMinutes(sanitizedRetentionIntervalMinutes);
            config.setCheckHistoryRetentionDays(sanitizedRetentionDays);
            config.setOutageRetentionEnabled(outageRetentionEnabled);
            config.setOutageRetentionIntervalHours(sanitizedOutageRetentionIntervalHours);
            config.setOutageRetentionDays(sanitizedOutageRetentionDays);
            config.setDeleteOutagesOnResourceDelete(deleteOutagesOnResourceDelete);
            config.setDashboardAutoGroupThreshold(sanitizedDashboardAutoGroupThreshold);
            config.setDashboardDefaultView(normalizedDefaultView);
            config.setDashboardEnabledViews(String.join(",", enabledViews));
            config.setLatencyThresholdStyle(LatencyThresholdService.normalizeStyle(latencyThresholdStyle));
            config.setAvailabilityPercentageDecimalPlaces(sanitizedAvailabilityPercentageDecimalPlaces);
            config.setTimeZone(normalizedTimeZone);
            config.setFaviconEnabled(faviconEnabled);
            config.setFaviconRefreshIntervalMinutes(Math.max(1, faviconRefreshIntervalMinutes));
            config.setFaviconFollowUrlVisibility(faviconFollowUrlVisibility);
            resourceTypeConfigRepository.save(config);
        }
        redirectAttributes.addFlashAttribute("successMessage", "Settings saved successfully");
        return "redirect:/admin/settings";
    }

    @GetMapping("/embed")
    public String embedSettings(Model model) {
        model.addAttribute("embedPolicy", embedSettingsService.getPolicy().name());
        model.addAttribute("embedAllowedOrigins", embedSettingsService.listAllowedOrigins());
        model.addAttribute("resourceGroups", resourceGroupService.findAllHierarchical());
        return "admin/embed";
    }

    @PostMapping("/embed/policy")
    public String saveEmbedPolicy(@RequestParam(defaultValue = "ALLOW_ALL") String embedPolicy,
                                  RedirectAttributes redirectAttributes) {
        EmbedPolicy policy = EmbedPolicy.fromValue(embedPolicy);
        embedSettingsService.setPolicyForAllResourceTypes(policy);
        redirectAttributes.addFlashAttribute("successMessage", "Embed policy updated.");
        return "redirect:/admin/embed";
    }

    @PostMapping("/embed/origins/add")
    public String addEmbedOrigin(@RequestParam String origin,
                                 RedirectAttributes redirectAttributes) {
        try {
            boolean added = embedSettingsService.addAllowedOrigin(origin);
            if (added) {
                redirectAttributes.addFlashAttribute("successMessage", "Embed origin added.");
            } else {
                redirectAttributes.addFlashAttribute("errorMessage", "Origin already exists.");
            }
        } catch (IllegalArgumentException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/embed";
    }

    @PostMapping("/embed/origins/remove/{id}")
    public String removeEmbedOrigin(@PathVariable Long id,
                                    RedirectAttributes redirectAttributes) {
        embedSettingsService.removeAllowedOrigin(id);
        redirectAttributes.addFlashAttribute("successMessage", "Embed origin removed.");
        return "redirect:/admin/embed";
    }

    @PostMapping("/settings/cors/add")
    public String addCorsOrigin(@RequestParam String origin, RedirectAttributes redirectAttributes) {
        origin = origin.trim();
        if (origin.isBlank() || (!origin.startsWith("http://") && !origin.startsWith("https://"))) {
            redirectAttributes.addFlashAttribute("errorMessage", "Invalid origin. Use format: https://example.com");
            return "redirect:/admin/settings";
        }
        if (corsAllowedOriginRepository.existsByOrigin(origin)) {
            redirectAttributes.addFlashAttribute("errorMessage", "Origin already exists: " + origin);
        } else {
            corsAllowedOriginRepository.save(CorsAllowedOrigin.builder().origin(origin).build());
            redirectAttributes.addFlashAttribute("successMessage", "CORS origin added: " + origin);
        }
        return "redirect:/admin/settings";
    }

    @PostMapping("/settings/cors/remove/{id}")
    public String removeCorsOrigin(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        corsAllowedOriginRepository.deleteById(id);
        redirectAttributes.addFlashAttribute("successMessage", "CORS origin removed.");
        return "redirect:/admin/settings";
    }

    @GetMapping("/outages")
    public String outages(@RequestParam(defaultValue = "all") String status,
                          @RequestParam(defaultValue = "") String q,
                          Model model) {
        String normalizedStatus = normalizeOutageStatus(status);
        String normalizedQuery = q == null ? "" : q.trim();

        List<Outage> outages = outageService.findAll().stream()
                .filter(outage -> outageMatchesStatus(outage, normalizedStatus))
                .filter(outage -> outageMatchesQuery(outage, normalizedQuery))
                .limit(500)
                .toList();

        model.addAttribute("outages", outages);
        model.addAttribute("selectedStatus", normalizedStatus);
        model.addAttribute("searchQuery", normalizedQuery);
        return "admin/outages";
    }

    @PostMapping("/outages/delete/{id}")
    public String deleteOutage(@PathVariable Long id,
                               @RequestParam(defaultValue = "all") String status,
                               @RequestParam(defaultValue = "") String q,
                               RedirectAttributes redirectAttributes) {
        Outage outage = outageService.findById(id).orElse(null);
        if (outage == null) {
            redirectAttributes.addFlashAttribute("errorMessage", "Outage not found.");
            return buildOutagesRedirect(status, q);
        }

        outageService.deleteById(id);
        redirectAttributes.addFlashAttribute("successMessage", "Outage deleted successfully.");
        return buildOutagesRedirect(status, q);
    }

    @PostMapping("/outages/delete-selected")
    public String deleteSelectedOutages(@RequestParam(name = "outageIds", required = false) List<Long> outageIds,
                                        @RequestParam(defaultValue = "all") String status,
                                        @RequestParam(defaultValue = "") String q,
                                        RedirectAttributes redirectAttributes) {
        if (outageIds == null || outageIds.isEmpty()) {
            redirectAttributes.addFlashAttribute("errorMessage", "Select at least one outage to delete.");
            return buildOutagesRedirect(status, q);
        }

        int deleted = outageService.deleteByIds(outageIds);
        redirectAttributes.addFlashAttribute("successMessage", "Deleted " + deleted + " outage(s).");
        return buildOutagesRedirect(status, q);
    }

    @PostMapping("/outages/delete-resolved")
    public String deleteResolvedOutages(@RequestParam(defaultValue = "all") String status,
                                        @RequestParam(defaultValue = "") String q,
                                        RedirectAttributes redirectAttributes) {
        long deleted = outageService.deleteResolved();
        redirectAttributes.addFlashAttribute("successMessage", "Deleted " + deleted + " resolved outage(s).");
        return buildOutagesRedirect(status, q);
    }

    @GetMapping("/resources")
    public String resources(Model model) {
        List<MonitoredResource> resources = resourceService.findAll();
        List<ResourceGroupService.GroupNode> groups = resourceGroupService.flatten();

        model.addAttribute("resources", resources);
        model.addAttribute("resourceGroups", resourceGroupService.findAllHierarchical());
        model.addAttribute("groupVisibilityOptions", ResourceGroupVisibility.values());
        model.addAttribute("adminResourceGroups", buildAdminResourceGroups(resources, groups));
        model.addAttribute("resourceTypes", ResourceType.manuallyCreatable());
        return "admin/resources";
    }

    @PostMapping("/resources/reorder")
    public String reorderResources(@RequestParam(required = false) Long groupId,
                                   @RequestParam String orderedResourceIds,
                                   RedirectAttributes redirectAttributes) {
        if (orderedResourceIds == null || orderedResourceIds.isBlank()) {
            redirectAttributes.addFlashAttribute("errorMessage", "No resource order provided.");
            return "redirect:/admin/resources";
        }

        Map<Long, MonitoredResource> resourcesById = resourceService.findAll().stream()
                .collect(Collectors.toMap(MonitoredResource::getId, r -> r));

        ResourceGroup targetGroup = resolveGroup(groupId);
        int updated = 0;
        int reassigned = 0;
        int nextOrder = 0;
        String[] ids = orderedResourceIds.split(",");

        for (String rawId : ids) {
            String trimmed = rawId.trim();
            if (trimmed.isBlank()) {
                continue;
            }

            Long resourceId;
            try {
                resourceId = Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
                continue;
            }

            MonitoredResource resource = resourcesById.get(resourceId);
            if (resource == null) {
                continue;
            }

            boolean alreadyInGroup = targetGroup == null
                    ? resource.getGroups().isEmpty()
                    : resource.getGroups().stream().anyMatch(g -> Objects.equals(g.getId(), groupId));
            if (!alreadyInGroup) {
                if (targetGroup != null) {
                    resource.getGroups().add(targetGroup);
                }
                reassigned++;
            }

            resource.setDisplayOrder(nextOrder);
            resourceService.save(resource);
            nextOrder += 10;
            updated++;
        }

        redirectAttributes.addFlashAttribute(
                "successMessage",
                "Updated order for " + updated + " resources"
                        + (reassigned > 0 ? " and reassigned " + reassigned + "." : ".")
        );
        return "redirect:/admin/resources";
    }

    /**
     * Applies the layout of the resources page in one go. The {@code arrangement} lists, per group, the resources in display
     * order: {@code ungrouped:3,4;12:1,2;15:2}. A resource's groups become exactly the lists it appears in, so dragging a
     * resource from one group to another moves it. Resources that are not mentioned are left alone.
     */
    @PostMapping("/resources/arrange")
    public String arrangeResources(@RequestParam String arrangement, RedirectAttributes redirectAttributes) {
        Map<Long, MonitoredResource> resourcesById = resourceService.findAll().stream()
                .collect(Collectors.toMap(MonitoredResource::getId, r -> r));
        Map<Long, Set<ResourceGroup>> groupsByResource = new LinkedHashMap<>();
        Map<Long, Integer> orderByResource = new LinkedHashMap<>();

        for (String section : arrangement.split(";")) {
            int colon = section.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = section.substring(0, colon).trim();
            ResourceGroup group = null;
            if (!"ungrouped".equals(key)) {
                try {
                    group = resolveGroup(Long.parseLong(key));
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (group == null) {
                    continue;
                }
            }
            int position = 0;
            for (String rawId : section.substring(colon + 1).split(",")) {
                Long resourceId;
                try {
                    resourceId = Long.parseLong(rawId.trim());
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (!resourcesById.containsKey(resourceId)) {
                    continue;
                }
                Set<ResourceGroup> groups = groupsByResource.computeIfAbsent(resourceId, id -> new HashSet<>());
                if (group != null) {
                    groups.add(group);
                }
                orderByResource.putIfAbsent(resourceId, position * 10);
                position++;
            }
        }

        int changed = 0;
        for (Map.Entry<Long, Set<ResourceGroup>> entry : groupsByResource.entrySet()) {
            MonitoredResource resource = resourcesById.get(entry.getKey());
            Set<Long> before = resource.getGroups().stream().map(ResourceGroup::getId).collect(Collectors.toSet());
            Set<Long> after = entry.getValue().stream().map(ResourceGroup::getId).collect(Collectors.toSet());
            int order = orderByResource.get(entry.getKey());
            if (before.equals(after) && resource.getDisplayOrder() == order) {
                continue;
            }
            resource.getGroups().clear();
            resource.getGroups().addAll(entry.getValue());
            resource.setDisplayOrder(order);
            resourceService.save(resource);
            changed++;
        }
        redirectAttributes.addFlashAttribute("successMessage",
                changed == 0 ? "Nothing to change." : "Layout saved (" + changed + " resources updated).");
        return "redirect:/admin/resources";
    }

    /** Actions applied to several selected resources at once. */
    @PostMapping("/resources/bulk")
    public String bulkResourceAction(@RequestParam String action,
                                     @RequestParam(name = "resourceIds", required = false) List<Long> resourceIds,
                                     @RequestParam(required = false) Long groupId,
                                     RedirectAttributes redirectAttributes) {
        if (resourceIds == null || resourceIds.isEmpty()) {
            redirectAttributes.addFlashAttribute("errorMessage", "Select at least one resource first.");
            return "redirect:/admin/resources";
        }
        ResourceGroup group = resolveGroup(groupId);
        boolean needsGroup = switch (action) {
            case "add-to-group", "move-to-group", "remove-from-group" -> true;
            default -> false;
        };
        if (needsGroup && group == null) {
            redirectAttributes.addFlashAttribute("errorMessage", "Choose a group for this action.");
            return "redirect:/admin/resources";
        }

        int count = 0;
        for (Long id : new java.util.LinkedHashSet<>(resourceIds)) {
            Optional<MonitoredResource> found = resourceService.findById(id);
            if (found.isEmpty()) {
                continue;
            }
            MonitoredResource resource = found.get();
            switch (action) {
                case "add-to-group" -> resource.getGroups().add(group);
                case "move-to-group" -> {
                    resource.getGroups().clear();
                    resource.getGroups().add(group);
                }
                case "remove-from-group" -> resource.getGroups().removeIf(g -> Objects.equals(g.getId(), group.getId()));
                case "ungroup" -> resource.getGroups().clear();
                case "pause" -> resource.setActive(false);
                case "resume" -> resource.setActive(true);
                case "delete" -> {
                    resourceService.delete(id);
                    count++;
                    continue;
                }
                default -> {
                    redirectAttributes.addFlashAttribute("errorMessage", "Unknown action: " + action);
                    return "redirect:/admin/resources";
                }
            }
            resourceService.save(resource);
            count++;
        }
        String verb = switch (action) {
            case "add-to-group" -> "added to " + group.getName();
            case "move-to-group" -> "moved to " + group.getName();
            case "remove-from-group" -> "removed from " + group.getName();
            case "ungroup" -> "removed from all groups";
            case "pause" -> "paused";
            case "resume" -> "resumed";
            default -> "deleted";
        };
        redirectAttributes.addFlashAttribute("successMessage", count + " resource(s) " + verb + ".");
        return "redirect:/admin/resources";
    }

    @PostMapping("/resource-groups/add")
    public String addResourceGroup(@RequestParam String name,
                                   @RequestParam(defaultValue = "PUBLIC") ResourceGroupVisibility visibility,
                                   @RequestParam(defaultValue = "0") int displayOrder,
                                   @RequestParam(required = false) Long parentId,
                                   RedirectAttributes redirectAttributes) {
        if (name == null || name.isBlank()) {
            redirectAttributes.addFlashAttribute("errorMessage", "Group name is required.");
            return "redirect:/admin/resources";
        }

        ResourceGroup group = ResourceGroup.builder()
                .name(name.trim())
            .visibility(visibility == null ? ResourceGroupVisibility.PUBLIC : visibility)
                .displayOrder(displayOrder)
                .parent(resolveParent(parentId))
                .build();
        resourceGroupService.save(group);
        redirectAttributes.addFlashAttribute("successMessage", "Group added: " + group.getName());
        return "redirect:/admin/resources";
    }

    @PostMapping("/resource-groups/update/{id}")
    public String updateResourceGroup(@PathVariable Long id,
                                      @RequestParam String name,
                                      @RequestParam(defaultValue = "PUBLIC") ResourceGroupVisibility visibility,
                                      @RequestParam(defaultValue = "0") int displayOrder,
                                      @RequestParam(required = false) Long parentId,
                                      RedirectAttributes redirectAttributes) {
        resourceGroupService.findById(id).ifPresent(group -> {
            ResourceGroup previousParent = group.getParent();
            String previousName = group.getName();
            group.setName(name);
            group.setVisibility(visibility == null ? ResourceGroupVisibility.PUBLIC : visibility);
            group.setDisplayOrder(displayOrder);
            group.setParent(resolveParent(parentId));
            try {
                resourceGroupService.save(group);
                redirectAttributes.addFlashAttribute("successMessage", "Group updated: " + group.getName());
            } catch (IllegalArgumentException ex) {
                group.setParent(previousParent);
                group.setName(previousName);
                redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
            }
        });
        return "redirect:/admin/resources";
    }

    @PostMapping("/resource-groups/delete/{id}")
    public String deleteResourceGroup(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        int unassignedCount = resourceService.clearGroupAssignment(id);
        resourceGroupService.findById(id).ifPresent(group -> {
            resourceGroupService.delete(id);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Group deleted: " + group.getName() + " (" + unassignedCount + " resources unassigned)");
        });
        return "redirect:/admin/resources";
    }

    @GetMapping("/resources/export")
    public ResponseEntity<byte[]> exportResources() throws Exception {
        String yaml = resourceExchangeService.exportResourcesAsYaml();
        String fileName = "kairos-resources-" + applicationTimeService.format(applicationTimeService.now(), "yyyyMMdd-HHmmss") + ".yaml";

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .contentType(MediaType.parseMediaType("application/x-yaml"))
                .body(yaml.getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/resources/import")
    public String importResources(@RequestParam("file") MultipartFile file,
                                  RedirectAttributes redirectAttributes) {
        try {
            ResourceExchangeService.ImportResult result = resourceExchangeService.importResourcesFromYaml(file);
            String message = "Import finished: " + result.getImported() + " created, "
                    + result.getUpdated() + " updated, " + result.getSkipped() + " skipped.";
            redirectAttributes.addFlashAttribute("successMessage", message);

            if (!result.getNotes().isEmpty()) {
                redirectAttributes.addFlashAttribute("errorMessage", String.join(" | ", result.getNotes()));
            }
        } catch (IllegalArgumentException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        } catch (Exception ex) {
            redirectAttributes.addFlashAttribute("errorMessage", "Could not import YAML: " + ex.getMessage());
        }
        return "redirect:/admin/resources";
    }

    @PostMapping("/resources/add")
    public String addResource(@RequestParam String name,
                              @RequestParam ResourceType resourceType,
                              @RequestParam(defaultValue = "") String target,
                              @RequestParam(name = "skipTLS", defaultValue = "false") boolean skipTls,
                      @RequestParam(name = "recursive", defaultValue = "false") boolean recursive,
                              @RequestParam(name = "groupIds", required = false) List<Long> groupIds,
                              @RequestParam(defaultValue = "0") int displayOrder,
                              RedirectAttributes redirectAttributes) {
        if (resourceType != ResourceType.HEARTBEAT && (target == null || target.isBlank())) {
            redirectAttributes.addFlashAttribute("errorMessage", "A target is required.");
            return "redirect:/admin/resources";
        }
        MonitoredResource resource = MonitoredResource.builder()
                .name(name)
                .resourceType(resourceType)
                .target(target == null ? "" : target.trim())
                .skipTls(skipTls)
                .recursive(resourceType == ResourceType.DOCKER && recursive)
                .active(true)
                .displayOrder(displayOrder)
                .build();
        resolveGroups(groupIds).forEach(resource.getGroups()::add);
        MonitoredResource saved = resourceService.save(resource);
        checkExecutorService.runImmediateCheck(saved);
        redirectAttributes.addFlashAttribute("successMessage", "Resource added: " + name);
        return "redirect:/admin/resources";
    }

    @PostMapping("/resources/update/{id}")
    public String updateResourceGrouping(@PathVariable Long id,
                                         @RequestParam(name = "groupIds", required = false) List<Long> groupIds,
                                         @RequestParam(defaultValue = "0") int displayOrder,
                                         RedirectAttributes redirectAttributes) {
        resourceService.findById(id).ifPresent(resource -> {
            resource.getGroups().clear();
            resolveGroups(groupIds).forEach(resource.getGroups()::add);
            resource.setDisplayOrder(displayOrder);
            resourceService.save(resource);
            redirectAttributes.addFlashAttribute("successMessage", "Resource updated: " + resource.getName());
        });
        return "redirect:/admin/resources";
    }

    @GetMapping("/resources/edit/{id}")
    public String editResource(@PathVariable Long id,
                               Model model,
                               RedirectAttributes redirectAttributes) {
        return resourceService.findById(id)
                .map(resource -> {
                    model.addAttribute("resource", resource);
                    model.addAttribute("resourceGroups", resourceGroupService.findAllHierarchical());
                    model.addAttribute("resourceTypes", ResourceType.manuallyCreatable());
                    return "admin/resource-edit";
                })
                .orElseGet(() -> {
                    redirectAttributes.addFlashAttribute("errorMessage", "Resource not found.");
                    return "redirect:/admin/resources";
                });
    }

    @PostMapping("/resources/edit/{id}")
    public String updateResource(@PathVariable Long id,
                                 @RequestParam String name,
                                 @RequestParam ResourceType resourceType,
                                 @RequestParam String target,
                                 @RequestParam(name = "skipTLS", defaultValue = "false") boolean skipTls,
                                 @RequestParam(name = "recursive", defaultValue = "false") boolean recursive,
                                 @RequestParam(name = "groupIds", required = false) List<Long> groupIds,
                                 @RequestParam(defaultValue = "0") int displayOrder,
                                 @RequestParam(name = "httpMethod", required = false) String httpMethod,
                                 @RequestParam(name = "expectedStatusCodes", required = false) String expectedStatusCodes,
                                 @RequestParam(name = "bodyKeyword", required = false) String bodyKeyword,
                                 @RequestParam(name = "bodyKeywordRegex", defaultValue = "false") boolean bodyKeywordRegex,
                                 @RequestParam(name = "invertKeyword", defaultValue = "false") boolean invertKeyword,
                                 @RequestParam(name = "requestHeaders", required = false) String requestHeaders,
                                 @RequestParam(name = "requestBody", required = false) String requestBody,
                                 @RequestParam(name = "followRedirects", defaultValue = "false") boolean followRedirects,
                                 @RequestParam(name = "outageThreshold", required = false) Integer outageThreshold,
                                 @RequestParam(name = "recoveryThreshold", required = false) Integer recoveryThreshold,
                                 @RequestParam(name = "dnsRecordType", required = false) String dnsRecordType,
                                 @RequestParam(name = "dnsExpectedValue", required = false) String dnsExpectedValue,
                                 @RequestParam(name = "heartbeatIntervalSeconds", required = false) Integer heartbeatIntervalSeconds,
                                 @RequestParam(name = "heartbeatGraceSeconds", required = false) Integer heartbeatGraceSeconds,
                                 @RequestParam(name = "checkIntervalSeconds", required = false) Integer checkIntervalSeconds,
                                 @RequestParam(name = "timeoutSeconds", required = false) Integer timeoutSeconds,
                                 RedirectAttributes redirectAttributes) {
        String invalid = tech.wenisch.kairos.service.ResourceOptionsValidator.validate(
                new tech.wenisch.kairos.service.ResourceOptionsValidator.Options(resourceType, checkIntervalSeconds,
                        timeoutSeconds, outageThreshold, recoveryThreshold, heartbeatIntervalSeconds,
                        heartbeatGraceSeconds, expectedStatusCodes, bodyKeyword, bodyKeywordRegex, requestHeaders));
        if (invalid != null) {
            redirectAttributes.addFlashAttribute("errorMessage", invalid);
            return "redirect:/admin/resources/edit/" + id;
        }
        resourceService.findById(id).ifPresentOrElse(resource -> {
            if (resourceType == ResourceType.DNS) {
                resource.setDnsRecordType(blankToNull(dnsRecordType));
                resource.setDnsExpectedValue(blankToNull(dnsExpectedValue));
            }
            if (resourceType == ResourceType.HEARTBEAT) {
                resource.setHeartbeatIntervalSeconds(heartbeatIntervalSeconds);
                resource.setHeartbeatGraceSeconds(heartbeatGraceSeconds);
            } else {
                // The push URL must stop working when the resource is no longer a heartbeat monitor.
                resource.setHeartbeatToken(null);
            }
            if (resourceType == ResourceType.HTTP) {
                resource.setHttpMethod(blankToNull(httpMethod));
                resource.setExpectedStatusCodes(blankToNull(expectedStatusCodes));
                resource.setBodyKeyword(blankToNull(bodyKeyword));
                resource.setBodyKeywordRegex(bodyKeywordRegex);
                resource.setInvertKeyword(invertKeyword);
                resource.setRequestHeaders(blankToNull(requestHeaders));
                resource.setRequestBody(blankToNull(requestBody));
                resource.setFollowRedirects(followRedirects);
            }
            resource.setOutageThreshold(outageThreshold);
            resource.setRecoveryThreshold(recoveryThreshold);
            resource.setCheckIntervalSeconds(checkIntervalSeconds);
            resource.setTimeoutSeconds(resourceType == ResourceType.DOCKER ? null : timeoutSeconds);
            resource.setName(name == null ? "" : name.trim());
            resource.setResourceType(resourceType);
            resource.setTarget(target == null ? "" : target.trim());
            resource.setSkipTls(skipTls);
            resource.setRecursive(resourceType == ResourceType.DOCKER && recursive);
            resource.getGroups().clear();
            resolveGroups(groupIds).forEach(resource.getGroups()::add);
            resource.setDisplayOrder(displayOrder);
            MonitoredResource saved = resourceService.save(resource);
            checkExecutorService.runImmediateCheck(saved);
            redirectAttributes.addFlashAttribute("successMessage", "Resource updated: " + resource.getName());
        }, () -> redirectAttributes.addFlashAttribute("errorMessage", "Resource not found."));
        return "redirect:/admin/resources";
    }

    @PostMapping("/resources/heartbeat-token/{id}")
    public String regenerateHeartbeatToken(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        resourceService.findById(id)
                .filter(r -> r.getResourceType() == ResourceType.HEARTBEAT)
                .ifPresentOrElse(resource -> {
                    resource.setHeartbeatToken(tech.wenisch.kairos.service.HeartbeatService.newToken());
                    resourceService.save(resource);
                    redirectAttributes.addFlashAttribute("successMessage",
                            "New heartbeat URL created. The previous URL no longer works.");
                }, () -> redirectAttributes.addFlashAttribute("errorMessage", "Heartbeat resource not found."));
        return "redirect:/admin/resources/edit/" + id;
    }

    @PostMapping("/resources/delete/{id}")
    public String deleteResource(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        resourceService.findById(id).ifPresent(r -> {
            resourceService.delete(id);
            redirectAttributes.addFlashAttribute("successMessage", "Resource deleted: " + r.getName());
        });
        return "redirect:/admin/resources";
    }

    @GetMapping("/resource-types")
    public String resourceTypes(Model model) {
        model.addAttribute("configs", resourceTypeConfigRepository.findAll());
        return "admin/resource-types";
    }

    @PostMapping("/resource-types/update")
    public String updateResourceType(@RequestParam Long id,
                                     @RequestParam int checkIntervalMinutes,
                                     @RequestParam int parallelism,
                                     @RequestParam(defaultValue = "3") int outageThreshold,
                                     @RequestParam(defaultValue = "2") int recoveryThreshold,
                                     @RequestParam(defaultValue = "0") int latencyThresholdMs,
                                     RedirectAttributes redirectAttributes) {
        resourceTypeConfigRepository.findById(id).ifPresent(config -> {
            config.setCheckIntervalMinutes(checkIntervalMinutes);
            config.setParallelism(parallelism);
            config.setOutageThreshold(Math.max(1, outageThreshold));
            config.setRecoveryThreshold(Math.max(1, recoveryThreshold));
            config.setLatencyThresholdMs(LatencyThresholdService.sanitizeThreshold(latencyThresholdMs));
            resourceTypeConfigRepository.save(config);
        });
        redirectAttributes.addFlashAttribute("successMessage", "Configuration updated");
        return "redirect:/admin/resource-types";
    }

    @PostMapping("/resource-types/{configId}/auth/add")
    public String addAuth(@PathVariable Long configId,
                          @RequestParam String name,
                          @RequestParam String urlPattern,
                          @RequestParam String username,
                          @RequestParam String password,
                          RedirectAttributes redirectAttributes) {
        resourceTypeConfigRepository.findById(configId).ifPresent(config -> {
            ResourceTypeAuth auth = ResourceTypeAuth.builder()
                    .resourceTypeConfig(config)
                    .name(name)
                    .authType(AuthType.BASIC)
                    .urlPattern(urlPattern)
                    .username(username)
                    .password(password)
                    .build();
            resourceTypeAuthRepository.save(auth);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Authentication '" + name + "' added to " + config.getTypeName());
        });
        return "redirect:/admin/resource-types";
    }

    @PostMapping("/resource-types/auth/delete/{authId}")
    public String deleteAuth(@PathVariable Long authId, RedirectAttributes redirectAttributes) {
        resourceTypeAuthRepository.findById(authId).ifPresent(auth -> {
            redirectAttributes.addFlashAttribute("successMessage",
                    "Authentication '" + auth.getName() + "' deleted");
            resourceTypeAuthRepository.delete(auth);
        });
        return "redirect:/admin/resource-types";
    }

    @GetMapping("/resource-discovery")
    public String resourceDiscovery(Model model) {
        model.addAttribute("discoveryServices", resourceDiscoveryManagementService.findAll());
        model.addAttribute("configs", resourceDiscoveryManagementService.findAllConfigs());
        model.addAttribute("discoveryServiceTypes", DiscoveryServiceType.values());
        return "admin/resource-discovery";
    }

    @PostMapping("/resource-discovery/add")
    public String addResourceDiscovery(@RequestParam String name,
                                       @RequestParam DiscoveryServiceType type,
                                       @RequestParam String target,
                                       @RequestParam(name = "skipTLS", defaultValue = "false") boolean skipTls,
                                       @RequestParam(name = "recursive", defaultValue = "false") boolean recursive,
                                       @RequestParam(name = "active", defaultValue = "false") boolean active,
                                       @RequestParam(name = "onlyTaggedResources", defaultValue = "false") boolean onlyTaggedResources,
                                       @RequestParam(name = "latestTagOnly", defaultValue = "false") boolean latestTagOnly,
                                       RedirectAttributes redirectAttributes) {
        ResourceDiscovery discovery = ResourceDiscovery.builder()
                .name(name)
                .type(type)
                .target(target)
                .skipTls(skipTls)
                .recursive(recursive)
                .active(active)
                .onlyTaggedResources(onlyTaggedResources)
                .latestTagOnly(latestTagOnly)
                .build();
        resourceDiscoveryManagementService.save(discovery);
        redirectAttributes.addFlashAttribute("successMessage", "Resource discovery service added: " + name);
        return "redirect:/admin/resource-discovery";
    }

    @GetMapping("/resource-discovery/edit/{id}")
    public String editResourceDiscovery(@PathVariable Long id,
                                        Model model,
                                        RedirectAttributes redirectAttributes) {
        return resourceDiscoveryManagementService.findById(id)
                .map(discovery -> {
                    model.addAttribute("discovery", discovery);
                    model.addAttribute("discoveryServiceTypes", DiscoveryServiceType.values());
                    return "admin/resource-discovery-edit";
                })
                .orElseGet(() -> {
                    redirectAttributes.addFlashAttribute("errorMessage", "Discovery service not found.");
                    return "redirect:/admin/resource-discovery";
                });
    }

    @PostMapping("/resource-discovery/edit/{id}")
    public String updateResourceDiscovery(@PathVariable Long id,
                                          @RequestParam String name,
                                          @RequestParam DiscoveryServiceType type,
                                          @RequestParam String target,
                                          @RequestParam(name = "skipTLS", defaultValue = "false") boolean skipTls,
                                          @RequestParam(name = "recursive", defaultValue = "false") boolean recursive,
                                          @RequestParam(name = "active", defaultValue = "false") boolean active,
                                          @RequestParam(name = "onlyTaggedResources", defaultValue = "false") boolean onlyTaggedResources,
                                          @RequestParam(name = "latestTagOnly", defaultValue = "false") boolean latestTagOnly,
                                          RedirectAttributes redirectAttributes) {
        resourceDiscoveryManagementService.findById(id).ifPresentOrElse(discovery -> {
            discovery.setName(name == null ? "" : name.trim());
            discovery.setType(type);
            discovery.setTarget(target == null ? "" : target.trim());
            discovery.setSkipTls(skipTls);
            discovery.setRecursive(recursive);
            discovery.setActive(active);
            discovery.setOnlyTaggedResources(onlyTaggedResources);
            discovery.setLatestTagOnly(latestTagOnly);
            resourceDiscoveryManagementService.save(discovery);
            redirectAttributes.addFlashAttribute("successMessage", "Discovery service updated: " + discovery.getName());
        }, () -> redirectAttributes.addFlashAttribute("errorMessage", "Discovery service not found."));
        return "redirect:/admin/resource-discovery";
    }

    @PostMapping("/resource-discovery/delete/{id}")
    public String deleteResourceDiscovery(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        resourceDiscoveryManagementService.findById(id).ifPresent(discovery -> {
            resourceDiscoveryManagementService.delete(id);
            redirectAttributes.addFlashAttribute("successMessage", "Discovery service deleted: " + discovery.getName());
        });
        return "redirect:/admin/resource-discovery";
    }

    @PostMapping("/resource-discovery/config/update")
    public String updateDiscoveryConfig(@RequestParam Long id,
                                        @RequestParam int syncIntervalMinutes,
                                        @RequestParam int parallelism,
                                        RedirectAttributes redirectAttributes) {
        resourceDiscoveryManagementService.findConfigById(id).ifPresent(config -> {
            config.setSyncIntervalMinutes(Math.max(1, syncIntervalMinutes));
            config.setParallelism(Math.max(1, parallelism));
            resourceDiscoveryManagementService.saveConfig(config);
        });
        redirectAttributes.addFlashAttribute("successMessage", "Discovery configuration updated");
        return "redirect:/admin/resource-discovery";
    }

    @PostMapping("/resource-discovery/{configId}/auth/add")
    public String addDiscoveryAuth(@PathVariable Long configId,
                                   @RequestParam String name,
                                   @RequestParam String urlPattern,
                       @RequestParam(defaultValue = "BASIC") AuthType authType,
                       @RequestParam(required = false) String username,
                                   @RequestParam String password,
                                   RedirectAttributes redirectAttributes) {
        resourceDiscoveryManagementService.findConfigById(configId).ifPresent(config -> {
            String normalizedUsername = username == null ? null : username.trim();
            if (normalizedUsername != null && normalizedUsername.isBlank()) {
            normalizedUsername = null;
            }
            DiscoveryServiceAuth auth = DiscoveryServiceAuth.builder()
                    .discoveryServiceConfig(config)
                    .name(name)
                .authType(authType)
                    .urlPattern(urlPattern)
                .username(normalizedUsername)
                    .password(password)
                    .build();
            discoveryServiceAuthRepository.save(auth);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Authentication '" + name + "' added to " + config.getTypeName());
        });
        return "redirect:/admin/resource-discovery";
    }

    @PostMapping("/resource-discovery/auth/delete/{authId}")
    public String deleteDiscoveryAuth(@PathVariable Long authId, RedirectAttributes redirectAttributes) {
        discoveryServiceAuthRepository.findById(authId).ifPresent(auth -> {
            redirectAttributes.addFlashAttribute("successMessage",
                    "Authentication '" + auth.getName() + "' deleted");
            discoveryServiceAuthRepository.delete(auth);
        });
        return "redirect:/admin/resource-discovery";
    }

    @PostMapping("/resource-discovery/sync/{id}")
    public String syncResourceDiscovery(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        resourceDiscoveryManagementService.findById(id).ifPresentOrElse(discovery -> {
            boolean triggered = checkExecutorService.runImmediateDiscoverySync(discovery);
            if (triggered) {
                redirectAttributes.addFlashAttribute("successMessage", "Discovery sync queued: " + discovery.getName());
            } else {
                redirectAttributes.addFlashAttribute("errorMessage", "Could not queue discovery sync for: " + discovery.getName());
            }
        }, () -> redirectAttributes.addFlashAttribute("errorMessage", "Discovery service not found."));
        return "redirect:/admin/resource-discovery";
    }

    @GetMapping("/users")
    public String users(Model model) {
        model.addAttribute("users", userService.findAll());
        model.addAttribute("userRoles", UserRole.values());
        return "admin/users";
    }

    @PostMapping("/users/update-role/{id}")
    public String updateUserRole(@PathVariable Long id,
                                 @RequestParam UserRole role,
                                 Authentication authentication,
                                 RedirectAttributes redirectAttributes) {
        AppUser updatedUser = userService.updateRole(id, role).orElse(null);
        if (updatedUser == null) {
            redirectAttributes.addFlashAttribute("errorMessage", "User not found.");
            return "redirect:/admin/users";
        }

        refreshAuthenticationIfCurrentUser(authentication, updatedUser);
        redirectAttributes.addFlashAttribute("successMessage",
                "User role updated: " + updatedUser.getEmail() + " -> " + updatedUser.getRole());

        if (authentication != null
                && updatedUser.getEmail().equals(currentAuthenticatedEmail(authentication))
                && updatedUser.getRole() != UserRole.ADMIN) {
            return "redirect:/";
        }
        return "redirect:/admin/users";
    }

    @PostMapping("/users/update-password/{id}")
    public String updateUserPassword(@PathVariable Long id,
                                     @RequestParam String password,
                                     @RequestParam String passwordConfirmation,
                                     RedirectAttributes redirectAttributes) {
        if (!Objects.equals(password, passwordConfirmation)) {
            redirectAttributes.addFlashAttribute("errorMessage", "The passwords do not match.");
            return "redirect:/admin/users";
        }
        try {
            AppUser updatedUser = userService.updatePassword(id, password).orElse(null);
            if (updatedUser == null) {
                redirectAttributes.addFlashAttribute("errorMessage", "User not found.");
            } else {
                redirectAttributes.addFlashAttribute("successMessage",
                        "Password updated: " + updatedUser.getEmail());
            }
        } catch (IllegalArgumentException | IllegalStateException exception) {
            redirectAttributes.addFlashAttribute("errorMessage", exception.getMessage());
        }
        return "redirect:/admin/users";
    }

    @GetMapping("/api-keys")
    public String apiKeys(Model model) {
        model.addAttribute("apiKeys", apiKeyService.findAllOrderedByCreatedAtDesc());
        model.addAttribute("apiKeyPermissions", ApiKeyPermission.values());
        return "admin/api-keys";
    }

    @PostMapping("/api-keys/add")
    public String addApiKey(@RequestParam String name,
                            @RequestParam(required = false) Set<ApiKeyPermission> permissions,
                            Authentication authentication,
                            RedirectAttributes redirectAttributes) {
        if (name == null || name.isBlank()) {
            redirectAttributes.addFlashAttribute("errorMessage", "Enter a name for the API key.");
            return "redirect:/admin/api-keys";
        }
        if (permissions == null || permissions.isEmpty()) {
            redirectAttributes.addFlashAttribute("errorMessage", "Select at least one API key permission.");
            return "redirect:/admin/api-keys";
        }
        String creator = authentication != null ? authentication.getName() : "system";
        ApiKeyService.CreatedApiKey createdApiKey = apiKeyService.create(name.trim(), creator, permissions);
        redirectAttributes.addFlashAttribute("successMessage", "API key created: " + createdApiKey.apiKey().getName());
        redirectAttributes.addFlashAttribute("newApiKeyToken", createdApiKey.token());
        return "redirect:/admin/api-keys";
    }

    @PostMapping("/api-keys/update/{id}")
    public String updateApiKeyPermissions(@PathVariable Long id,
                                          @RequestParam(required = false) Set<ApiKeyPermission> permissions,
                                          RedirectAttributes redirectAttributes) {
        if (permissions == null || permissions.isEmpty()) {
            redirectAttributes.addFlashAttribute("errorMessage", "Select at least one API key permission.");
            return "redirect:/admin/api-keys";
        }
        apiKeyService.updatePermissions(id, permissions).ifPresentOrElse(
                apiKey -> redirectAttributes.addFlashAttribute("successMessage",
                        "Permissions updated: " + apiKey.getName()),
                () -> redirectAttributes.addFlashAttribute("errorMessage", "API key not found."));
        return "redirect:/admin/api-keys";
    }

    @PostMapping("/api-keys/delete/{id}")
    public String deleteApiKey(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        apiKeyService.findById(id).ifPresent(apiKey -> {
            apiKeyService.delete(id);
            redirectAttributes.addFlashAttribute("successMessage", "API key deleted: " + apiKey.getName());
        });
        return "redirect:/admin/api-keys";
    }

    @GetMapping("/announcements")
    public String announcements(Model model) {
        model.addAttribute("announcements", announcementService.findAllOrderedByCreatedAtDesc());
        return "admin/announcements";
    }

    @GetMapping("/announcements/new")
    public String newAnnouncement(Model model) {
        Announcement announcement = Announcement.builder()
                .active(true)
                .kind(AnnouncementKind.INFORMATION)
                .build();
        model.addAttribute("announcement", announcement);
        model.addAttribute("announcementKinds", AnnouncementKind.values());
        model.addAttribute("formAction", "/admin/announcements/add");
        model.addAttribute("pageTitle", "Create Announcement");
        model.addAttribute("submitLabel", "Create Announcement");
        return "admin/announcement-form";
    }

    @PostMapping("/announcements/add")
    public String addAnnouncement(@RequestParam AnnouncementKind kind,
                                  @RequestParam String content,
                                  @RequestParam(defaultValue = "false") boolean active,
                                  @RequestParam(required = false) String activeUntil,
                      Authentication authentication,
                                  RedirectAttributes redirectAttributes) {
        Announcement announcement = Announcement.builder()
                .kind(kind)
                .content(content)
            .createdBy(authentication != null ? authentication.getName() : "system")
                .active(active)
                .activeUntil(parseDateTime(activeUntil))
                .build();
        announcementService.save(announcement);
        redirectAttributes.addFlashAttribute("successMessage", "Announcement created");
        return "redirect:/admin/announcements";
    }

    @GetMapping("/announcements/edit/{id}")
    public String editAnnouncement(@PathVariable Long id,
                                   Model model,
                                   RedirectAttributes redirectAttributes) {
        return announcementService.findById(id).map(announcement -> {
            model.addAttribute("announcement", announcement);
            model.addAttribute("announcementKinds", AnnouncementKind.values());
            model.addAttribute("formAction", "/admin/announcements/update/" + id);
            model.addAttribute("pageTitle", "Edit Announcement");
            model.addAttribute("submitLabel", "Update Announcement");
            return "admin/announcement-form";
        }).orElseGet(() -> {
            redirectAttributes.addFlashAttribute("errorMessage", "Announcement not found");
            return "redirect:/admin/announcements";
        });
    }

    @PostMapping("/announcements/update/{id}")
    public String updateAnnouncement(@PathVariable Long id,
                                     @RequestParam AnnouncementKind kind,
                                     @RequestParam String content,
                                     @RequestParam(defaultValue = "false") boolean active,
                                     @RequestParam(required = false) String activeUntil,
                                     RedirectAttributes redirectAttributes) {
        announcementService.findById(id).ifPresent(announcement -> {
            announcement.setKind(kind);
            announcement.setContent(content);
            announcement.setActive(active);
            announcement.setActiveUntil(parseDateTime(activeUntil));
            announcementService.save(announcement);
        });
        redirectAttributes.addFlashAttribute("successMessage", "Announcement updated");
        return "redirect:/admin/announcements";
    }

    @PostMapping("/announcements/delete/{id}")
    public String deleteAnnouncement(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        announcementService.findById(id).ifPresent(a -> {
            announcementService.delete(id);
            redirectAttributes.addFlashAttribute("successMessage", "Announcement deleted");
        });
        return "redirect:/admin/announcements";
    }

    @PostMapping("/users/add")
    public String addUser(@RequestParam String email,
                          @RequestParam String password,
                          @RequestParam(defaultValue = "USER") UserRole role,
                          RedirectAttributes redirectAttributes) {
        try {
            userService.createUser(email, password, role);
            redirectAttributes.addFlashAttribute("successMessage", "User created: " + email);
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Error creating user: " + e.getMessage());
        }
        return "redirect:/admin/users";
    }

    @PostMapping("/users/delete/{id}")
    public String deleteUser(@PathVariable Long id, RedirectAttributes redirectAttributes) {
        userService.findById(id).ifPresent(u -> {
            userService.deleteUser(id);
            redirectAttributes.addFlashAttribute("successMessage", "User deleted: " + u.getEmail());
        });
        return "redirect:/admin/users";
    }

    private LocalDateTime parseDateTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return applicationTimeService.parseDisplayDateTime(value);
    }

    private ResourceGroup resolveGroup(Long groupId) {
        if (groupId == null || groupId <= 0) {
            return null;
        }
        return resourceGroupService.findById(groupId).orElse(null);
    }

    private Set<ResourceGroup> resolveGroups(List<Long> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return new HashSet<>();
        }
        Set<ResourceGroup> groups = new HashSet<>();
        for (Long gid : groupIds) {
            ResourceGroup g = resolveGroup(gid);
            if (g != null) {
                groups.add(g);
            }
        }
        return groups;
    }

    private String normalizeOutageStatus(String status) {
        if (status == null) {
            return "all";
        }

        return switch (status.toLowerCase()) {
            case "active", "resolved", "all" -> status.toLowerCase();
            default -> "all";
        };
    }

    private boolean outageMatchesStatus(Outage outage, String status) {
        if ("active".equals(status)) {
            return outage.isActive();
        }
        if ("resolved".equals(status)) {
            return !outage.isActive();
        }
        return true;
    }

    private boolean outageMatchesQuery(Outage outage, String query) {
        if (query == null || query.isBlank()) {
            return true;
        }

        String haystack = String.valueOf(outage.getId());
        if (outage.getResource() != null && outage.getResource().getName() != null) {
            haystack = haystack + " " + outage.getResource().getName();
        }
        return haystack.toLowerCase().contains(query.toLowerCase());
    }

    private String buildOutagesRedirect(String status, String query) {
        String normalizedStatus = normalizeOutageStatus(status);
        String normalizedQuery = query == null ? "" : query.trim();
        String encodedQuery = UriUtils.encodeQueryParam(normalizedQuery, StandardCharsets.UTF_8);
        return "redirect:/admin/outages?status=" + normalizedStatus + "&q=" + encodedQuery;
    }

    private List<AdminResourceGroupViewModel> buildAdminResourceGroups(List<MonitoredResource> resources,
                                                                        List<ResourceGroupService.GroupNode> groups) {
        Map<Long, List<MonitoredResource>> byGroupId = new LinkedHashMap<>();
        Map<String, ResourceDiscovery> discoveryByManagedGroupName = new LinkedHashMap<>();
        List<MonitoredResource> ungrouped = new ArrayList<>();

        for (ResourceDiscovery discovery : resourceDiscoveryManagementService.findAll()) {
            for (String managedGroupName : resourceDiscoveryManagementService.managedGroupNames(discovery)) {
                discoveryByManagedGroupName.put(managedGroupName, discovery);
            }
        }

        for (MonitoredResource resource : resources) {
            if (resource.getGroups().isEmpty()) {
                ungrouped.add(resource);
                continue;
            }
            for (ResourceGroup g : resource.getGroups()) {
                byGroupId.computeIfAbsent(g.getId(), ignored -> new ArrayList<>()).add(resource);
            }
        }

        List<AdminResourceGroupViewModel> result = new ArrayList<>();

        for (ResourceGroupService.GroupNode node : groups) {
            ResourceGroup group = node.group();
            List<MonitoredResource> groupedResources = byGroupId.getOrDefault(group.getId(), new ArrayList<>());
            result.add(AdminResourceGroupViewModel.builder()
                    .groupId(group.getId())
                    .group(group)
                    .depth(node.depth())
                    .path(node.path())
                    .descendantIds(collectDescendantIds(node))
                    .groupName(group.getName())
                    .ungrouped(false)
                    .resources(groupedResources)
                    .resourceDiscovery(discoveryByManagedGroupName.get(group.getName()))
                    .build());
        }

        result.add(AdminResourceGroupViewModel.builder()
                .groupId(null)
                .groupName("Ungrouped")
                .ungrouped(true)
                .resources(ungrouped)
                .build());
        return result;
    }

    private static String collectDescendantIds(ResourceGroupService.GroupNode node) {
        List<String> ids = new ArrayList<>();
        java.util.ArrayDeque<ResourceGroupService.GroupNode> stack = new java.util.ArrayDeque<>(node.children());
        while (!stack.isEmpty()) {
            ResourceGroupService.GroupNode current = stack.pop();
            ids.add(String.valueOf(current.id()));
            current.children().forEach(stack::push);
        }
        return String.join(",", ids);
    }

    private ResourceGroup resolveParent(Long parentId) {
        return parentId == null ? null : resourceGroupService.findById(parentId).orElse(null);
    }

    private void refreshAuthenticationIfCurrentUser(Authentication authentication, AppUser updatedUser) {
        if (authentication == null || !updatedUser.getEmail().equals(currentAuthenticatedEmail(authentication))) {
            return;
        }
        UsernamePasswordAuthenticationToken refreshedAuthentication = new UsernamePasswordAuthenticationToken(
                authentication.getPrincipal(),
                authentication.getCredentials(),
                List.of(new SimpleGrantedAuthority("ROLE_" + updatedUser.getRole().name()))
        );
        refreshedAuthentication.setDetails(authentication.getDetails());
        SecurityContextHolder.getContext().setAuthentication(refreshedAuthentication);
    }

    private String currentAuthenticatedEmail(Authentication authentication) {
        if (authentication == null) {
            return "";
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof OidcUser oidcUser) {
            return firstNonBlank(oidcUser.getEmail(), oidcUser.getPreferredUsername());
        }
        if (principal instanceof OAuth2User oauth2User) {
            return firstNonBlank(stringValue(oauth2User.getAttribute("email")),
                    stringValue(oauth2User.getAttribute("preferred_username")),
                    authentication.getName());
        }
        return firstNonBlank(authentication.getName());
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private String stringValue(Object value) {
        return value instanceof String string ? string : "";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
