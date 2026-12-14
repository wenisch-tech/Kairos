package tech.wenisch.kairos.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;
import tech.wenisch.kairos.entity.AuthType;
import tech.wenisch.kairos.entity.DiscoveryServiceAuth;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceDiscovery;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Base64;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Common part of the discoveries that read externally reachable hosts from a cluster API
 * (OpenShift routes, Kubernetes ingresses). Each namespace / project becomes a sub-group and
 * each host an {@link ResourceType#HTTP} resource.
 */
@Slf4j
abstract class ClusterHostSyncService {

    private static final String USER_AGENT = "Kairos-ClusterDiscovery/1.0";
    protected static final String SCRAPE_ANNOTATION = "kairos.wenisch.tech/scrape";

    private final ResourceService resourceService;
    private final ResourceDiscoveryManagementService resourceDiscoveryManagementService;
    private final MonitoredResourceRepository resourceRepository;
    private final ResourceGroupRepository resourceGroupRepository;
    private final ResourceStatusStreamService resourceStatusStreamService;
    private final HttpCheckService httpCheckService;
    private final ProxySettingsService proxySettingsService;
    private final TrustedCertificateService trustedCertificateService;

    protected final ObjectMapper objectMapper = new ObjectMapper();

    protected ClusterHostSyncService(
            ResourceService resourceService,
            ResourceDiscoveryManagementService resourceDiscoveryManagementService,
            MonitoredResourceRepository resourceRepository,
            ResourceGroupRepository resourceGroupRepository,
            ResourceStatusStreamService resourceStatusStreamService,
            HttpCheckService httpCheckService,
            ProxySettingsService proxySettingsService,
            TrustedCertificateService trustedCertificateService) {
        this.resourceService = resourceService;
        this.resourceDiscoveryManagementService = resourceDiscoveryManagementService;
        this.resourceRepository = resourceRepository;
        this.resourceGroupRepository = resourceGroupRepository;
        this.resourceStatusStreamService = resourceStatusStreamService;
        this.httpCheckService = httpCheckService;
        this.proxySettingsService = proxySettingsService;
        this.trustedCertificateService = trustedCertificateService;
    }

    /** A reachable URL found in a namespace; {@code name} is unique within that namespace. */
    protected record Host(String name, String url, boolean scrapeAnnotated) {}

    /** The {@code DiscoveryServiceType} name, used to look up credentials. */
    protected abstract String serviceType();

    /** Used in log messages and errors. */
    protected abstract String label();

    /** Endpoints listing the namespaces; tried in order. */
    protected abstract List<String> namespaceListUrls(String apiUrl);

    protected abstract String hostListUrl(String apiUrl, String namespace);

    /** Parses one item of the list returned by {@link #hostListUrl}. */
    protected abstract List<Host> parseHosts(JsonNode item);

    @Transactional
    public void sync(ResourceDiscovery sourceResource) {
        String apiUrl = normalizeApiUrl(sourceResource.getTarget());
        log.debug("Starting {} discovery sync for API: {}", label(), apiUrl);

        Optional<DiscoveryServiceAuth> auth = resourceDiscoveryManagementService.findMatchingAuth(apiUrl, serviceType());
        Set<String> namespaces = discoverNamespaces(apiUrl, auth, sourceResource);
        if (namespaces.isEmpty()) {
            // Leave the known resources alone: an unreachable API must not delete them.
            return;
        }

        ResourceGroup mainGroup = resourceDiscoveryManagementService.findOrCreateManagedGroup(sourceResource);
        Map<String, MonitoredResource> existingResourcesByTarget = buildExistingResourcesMap();
        Set<String> desiredTargets = new HashSet<>();
        boolean complete = true;
        int displayOrder = 0;

        for (String namespace : namespaces.stream().sorted().toList()) {
            try {
                ResourceGroup namespaceGroup = findOrCreateNamespaceGroup(mainGroup.getName() + "/" + namespace);

                List<Host> hosts = discoverHosts(apiUrl, namespace, auth, sourceResource);
                log.debug("Discovered {} {}s in namespace '{}'", hosts.size(), label(), namespace);

                for (Host host : hosts.stream().sorted(Comparator.comparing(Host::name)).toList()) {
                    String targetKey = host.url().toLowerCase(Locale.ROOT);
                    desiredTargets.add(targetKey);

                    String resourceName = namespace + "/" + host.name();
                    MonitoredResource resource = existingResourcesByTarget.get(targetKey);
                    boolean isNew = resource == null;

                    if (resource == null) {
                        resource = MonitoredResource.builder()
                                .name(resourceName)
                                .resourceType(ResourceType.HTTP)
                                .target(host.url())
                                .skipTls(sourceResource.isSkipTls())
                                .recursive(false)
                                .displayOrder(displayOrder)
                                .active(true)
                                .build();
                        resource.getGroups().add(namespaceGroup);
                        resource.getGroups().add(mainGroup);
                    } else {
                        resource.setName(resourceName);
                        resource.setTarget(host.url());
                        resource.setResourceType(ResourceType.HTTP);
                        resource.setSkipTls(sourceResource.isSkipTls());
                        resource.setDisplayOrder(displayOrder);
                        resource.setActive(true);
                        if (!resource.getGroups().contains(namespaceGroup)) {
                            resource.getGroups().add(namespaceGroup);
                        }
                        if (!resource.getGroups().contains(mainGroup)) {
                            resource.getGroups().add(mainGroup);
                        }
                    }

                    MonitoredResource saved = resourceService.save(resource);

                    if (isNew) {
                        try {
                            resourceStatusStreamService.publishResourceChecking(saved);
                            httpCheckService.check(saved);
                        } catch (Exception ex) {
                            log.warn("Immediate check for newly created {} '{}' failed: {}",
                                    label(), saved.getTarget(), ex.getMessage());
                        }
                    }

                    existingResourcesByTarget.put(targetKey, saved);
                    displayOrder++;
                }
            } catch (Exception ex) {
                complete = false;
                log.warn("Failed to discover {}s in namespace '{}': {}", label(), namespace, ex.getMessage());
            }
        }

        int removed = complete ? removeVanished(mainGroup, desiredTargets) : 0;
        log.info("{} discovery sync finished for '{}' (total resources: {}, removed: {}{})",
                label(), sourceResource.getName(), desiredTargets.size(), removed,
                complete ? "" : ", cleanup skipped because of errors");
    }

    private int removeVanished(ResourceGroup mainGroup, Set<String> desiredTargets) {
        int removed = 0;
        for (MonitoredResource existing : resourceRepository
                .findByGroups_IdAndResourceType(mainGroup.getId(), ResourceType.HTTP)) {
            String key = existing.getTarget() == null ? "" : existing.getTarget().trim().toLowerCase(Locale.ROOT);
            if (!desiredTargets.contains(key)) {
                log.debug("Deleting {} resource '{}' (no longer discovered)", label(), existing.getTarget());
                resourceService.delete(existing.getId());
                removed++;
            }
        }
        return removed;
    }

    private String normalizeApiUrl(String target) {
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException(label() + ": API URL is required");
        }
        String normalized = target.trim();
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            normalized = "https://" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private Set<String> discoverNamespaces(String apiUrl, Optional<DiscoveryServiceAuth> auth,
                                           ResourceDiscovery sourceResource) {
        Set<String> namespaces = new LinkedHashSet<>();
        try {
            for (String url : namespaceListUrls(apiUrl)) {
                HttpResponse<String> response = sendGet(url, auth, sourceResource);

                if (response.statusCode() == 401) {
                    log.warn("Unauthorized access to the API at {}: check credentials", apiUrl);
                    return namespaces;
                }
                if (response.statusCode() == 404) {
                    log.debug("Namespace discovery endpoint not available at {}", url);
                    continue;
                }
                if (response.statusCode() != 200) {
                    log.warn("Failed to discover namespaces from {}: HTTP {}", url, response.statusCode());
                    return namespaces;
                }

                JsonNode items = objectMapper.readTree(response.body()).path("items");
                if (items.isArray()) {
                    for (JsonNode item : items) {
                        String name = item.path("metadata").path("name").asText(null);
                        if (name != null && !name.isBlank()) {
                            namespaces.add(name);
                        }
                    }
                }
                if (!namespaces.isEmpty()) {
                    return namespaces;
                }
            }
            log.warn("{} discovery found no namespaces at {}", label(), apiUrl);
        } catch (Exception ex) {
            log.warn("Error discovering namespaces at {}: {}", apiUrl, ex.getMessage());
        }
        return namespaces;
    }

    private List<Host> discoverHosts(String apiUrl, String namespace, Optional<DiscoveryServiceAuth> auth,
                                     ResourceDiscovery sourceResource) throws Exception {
        HttpResponse<String> response = sendGet(hostListUrl(apiUrl, namespace), auth, sourceResource);
        if (response.statusCode() == 403 || response.statusCode() == 404) {
            log.debug("No access or nothing found in namespace '{}': HTTP {}", namespace, response.statusCode());
            return List.of();
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }

        List<Host> hosts = new ArrayList<>();
        JsonNode items = objectMapper.readTree(response.body()).path("items");
        if (items.isArray()) {
            for (JsonNode item : items) {
                for (Host host : parseHosts(item)) {
                    if (sourceResource.isOnlyTaggedResources() && !host.scrapeAnnotated()) {
                        log.debug("Skipping '{}': only tagged resources enabled and annotation '{}' not present",
                                host.name(), SCRAPE_ANNOTATION);
                        continue;
                    }
                    hosts.add(host);
                }
            }
        }
        return hosts;
    }

    protected static boolean isScrapeAnnotated(JsonNode item) {
        return "true".equals(item.path("metadata").path("annotations").path(SCRAPE_ANNOTATION).asText(""));
    }

    private ResourceGroup findOrCreateNamespaceGroup(String groupName) {
        Optional<ResourceGroup> existing = resourceGroupRepository.findByNameIgnoreCase(groupName);
        if (existing.isPresent()) {
            return existing.get();
        }
        return resourceGroupRepository.save(ResourceGroup.builder()
                .name(groupName)
                .displayOrder(0)
                .build());
    }

    private Map<String, MonitoredResource> buildExistingResourcesMap() {
        Map<String, MonitoredResource> map = new HashMap<>();
        List<MonitoredResource> allHttpResources = resourceRepository.findByResourceType(ResourceType.HTTP);
        for (MonitoredResource resource : allHttpResources) {
            String target = resource.getTarget();
            if (target != null && !target.isBlank()) {
                String key = target.trim().toLowerCase(Locale.ROOT);
                map.put(key, resource);
            }
        }
        return map;
    }

    private HttpResponse<String> sendGet(String url,
                                        Optional<DiscoveryServiceAuth> auth,
                                        ResourceDiscovery sourceResource) throws Exception {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .GET();

        auth.ifPresent(value -> {
            if (shouldUseBearerAuth(value)) {
                if (value.getPassword() != null && !value.getPassword().isBlank()) {
                    requestBuilder.header("Authorization", "Bearer " + value.getPassword().trim());
                }
            } else if (value.getUsername() != null && !value.getUsername().isBlank()) {
                String encoded = Base64.getEncoder().encodeToString(
                        (value.getUsername() + ":" + (value.getPassword() == null ? "" : value.getPassword())).getBytes()
                );
                requestBuilder.header("Authorization", "Basic " + encoded);
            }
        });

        return getHttpClient(url, sourceResource.isSkipTls()).send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private boolean shouldUseBearerAuth(DiscoveryServiceAuth auth) {
        if (auth.getAuthType() == AuthType.BEARER) {
            return true;
        }

        String username = auth.getUsername() == null ? "" : auth.getUsername().trim();
        if (username.isBlank()) {
            return true;
        }

        String password = auth.getPassword() == null ? "" : auth.getPassword().trim();
        return password.startsWith("sha256~") || (password.startsWith("eyJ") && countOccurrences(password, '.') >= 2);
    }

    private int countOccurrences(String value, char needle) {
        int count = 0;
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) == needle) {
                count++;
            }
        }
        return count;
    }

    private HttpClient getHttpClient(String target, boolean skipTls) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL);

        proxySettingsService.resolveHttpProxyForTarget(target).ifPresent(endpoint -> {
            builder.proxy(ProxySelector.of(InetSocketAddress.createUnresolved(endpoint.host(), endpoint.port())));
            if (endpoint.hasCredentials()) {
                builder.authenticator(new Authenticator() {
                    @Override
                    protected PasswordAuthentication getPasswordAuthentication() {
                        return new PasswordAuthentication(
                                endpoint.username(),
                                endpoint.password().toCharArray());
                    }
                });
            }
        });

        if (skipTls) {
            return createInsecureHttpClient(builder);
        }
        trustedCertificateService.applyTo(builder);
        return builder.build();
    }

    private HttpClient createInsecureHttpClient(HttpClient.Builder builder) {
        try {
            TrustManager[] trustAllCerts = new TrustManager[]{
                    new X509TrustManager() {
                        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                    }
            };
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustAllCerts, new SecureRandom());
            SSLParameters sslParameters = new SSLParameters();
            sslParameters.setEndpointIdentificationAlgorithm(null);
            return builder
                    .sslContext(sslContext)
                    .sslParameters(sslParameters)
                    .build();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to initialize insecure HTTP client", ex);
        }
    }
}
