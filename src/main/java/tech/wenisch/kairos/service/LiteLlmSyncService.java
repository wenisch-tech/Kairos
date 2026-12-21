package tech.wenisch.kairos.service;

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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.DiscoveryServiceAuth;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceDiscovery;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Discovers the models of a LiteLLM proxy from its {@code /health} endpoint.
 * <p>
 * Every model reported in {@code healthy_endpoints} / {@code unhealthy_endpoints} becomes a
 * {@link ResourceType#LITELLM_MODEL} resource inside the discovery's managed group. The same call
 * records a {@link CheckResult} per model, so the status is tracked (and outages are opened /
 * closed) exactly like for any other resource. Models that disappear from the health report
 * are removed again.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LiteLlmSyncService {

    static final String SERVICE_TYPE = "LITELLM";
    private static final String USER_AGENT = "Kairos-LiteLLMSync/1.0";
    private static final int MAX_MESSAGE_LENGTH = 1900;
    /** LiteLLM's /health performs a live call per model, so it can take a while. */
    private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(120);

    private final ResourceService resourceService;
    private final ResourceDiscoveryManagementService resourceDiscoveryManagementService;
    private final MonitoredResourceRepository resourceRepository;
    private final CheckResultRepository checkResultRepository;
    private final OutageService outageService;
    private final MetricsService metricsService;
    private final ResourceStatusStreamService resourceStatusStreamService;
    private final ApplicationTimeService applicationTimeService;
    private final ProxySettingsService proxySettingsService;
    private final TrustedCertificateService trustedCertificateService;
    private final TransactionTemplate transactionTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** One model as reported by the health endpoint. */
    record ModelHealth(String name, String apiBase, boolean healthy, String message, String model) {
        ModelHealth(String name, String apiBase, boolean healthy, String message) {
            this(name, apiBase, healthy, message, null);
        }
    }

    /** A configured deployment from {@code /model/info}: the public (alias) name and what it routes to. */
    record Deployment(String name, String model, String apiBase) {}

    public void sync(ResourceDiscovery discovery) {
        String baseUrl = normalizeBaseUrl(discovery.getTarget());
        log.debug("Starting LiteLLM discovery sync for {}", baseUrl);

        // Network call happens outside of any DB transaction.
        List<ModelHealth> models;
        Long latencyMs;
        try {
            long startedNanos = System.nanoTime();
            HttpResponse<String> response = fetchHealth(baseUrl, discovery);
            latencyMs = (System.nanoTime() - startedNanos) / 1_000_000;
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw new IllegalStateException("LiteLLM rejected the credentials (HTTP " + response.statusCode()
                        + "). Add a bearer token for this URL under Resource Discovery > LITELLM.");
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException("LiteLLM health endpoint returned HTTP " + response.statusCode());
            }
            models = parseHealth(response.body(), fetchDeployments(baseUrl, discovery));
        } catch (Exception ex) {
            log.warn("LiteLLM health request to {} failed: {}", baseUrl, ex.getMessage());
            String reason = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            transactionTemplate.executeWithoutResult(status -> markAllUnavailable(discovery, baseUrl, reason, ex));
            return;
        }

        List<ModelHealth> finalModels = models;
        transactionTemplate.executeWithoutResult(status -> applyHealth(discovery, baseUrl, finalModels, latencyMs));
    }

    /**
     * @param latencyMs round-trip time of the {@code /health} request. LiteLLM probes all models
     *                  within that single call and does not report per-model timings, so every
     *                  model of this sync shares the same value.
     */
    private void applyHealth(ResourceDiscovery discovery, String baseUrl, List<ModelHealth> models, Long latencyMs) {
        ResourceGroup group = resourceDiscoveryManagementService.findOrCreateManagedGroup(discovery);
        Map<String, MonitoredResource> existing = existingByTarget(group);
        Set<String> desired = new HashSet<>();
        int displayOrder = 0;

        for (ModelHealth model : models) {
            String target = targetFor(baseUrl, model);
            String key = target.toLowerCase(Locale.ROOT);
            if (!desired.add(key)) {
                continue; // identical model + api base reported twice
            }

            MonitoredResource resource = existing.get(key);
            if (resource == null) {
                resource = MonitoredResource.builder()
                        .name(model.name())
                        .resourceType(ResourceType.LITELLM_MODEL)
                        .target(target)
                        .skipTls(discovery.isSkipTls())
                        .displayOrder(displayOrder)
                        .active(true)
                        .build();
                resource.getGroups().add(group);
            } else {
                resource.setName(model.name());
                resource.setSkipTls(discovery.isSkipTls());
                resource.setDisplayOrder(displayOrder);
                resource.setActive(true);
            }
            MonitoredResource saved = resourceService.save(resource);
            recordResult(saved, model.healthy() ? CheckStatus.AVAILABLE : CheckStatus.NOT_AVAILABLE,
                    model.message(), model.healthy() ? null : "LITELLM_UNHEALTHY", latencyMs);
            displayOrder++;
        }

        int removed = 0;
        for (Map.Entry<String, MonitoredResource> entry : existing.entrySet()) {
            if (!desired.contains(entry.getKey())) {
                log.debug("Deleting LiteLLM model resource '{}' (no longer reported)", entry.getValue().getName());
                resourceService.delete(entry.getValue().getId());
                removed++;
            }
        }
        log.info("LiteLLM discovery sync finished for '{}' (models: {}, removed: {})",
                discovery.getName(), desired.size(), removed);
    }

    /** The proxy itself could not be reached / queried: every known model is down. */
    private void markAllUnavailable(ResourceDiscovery discovery, String baseUrl, String reason, Exception cause) {
        ResourceGroup group = resourceDiscoveryManagementService.findOrCreateManagedGroup(discovery);
        CheckStatus status = CheckFailureClassifier.resolveStatus(cause);
        for (MonitoredResource resource : existingByTarget(group).values()) {
            recordResult(resource, status, "LiteLLM health check failed: " + reason, "LITELLM_UNREACHABLE", null);
        }
    }

    private void recordResult(MonitoredResource resource, CheckStatus status, String message, String errorCode,
            Long latencyMs) {
        CheckResult saved = checkResultRepository.save(CheckResult.builder()
                .resource(resource)
                .status(status)
                .checkedAt(applicationTimeService.now())
                .message(truncate(message))
                .errorCode(errorCode)
                .latencyMs(latencyMs)
                .build());
        metricsService.recordCheckResult(saved);
        outageService.evaluate(resource);
        try {
            resourceStatusStreamService.publishResourceUpdate(resource);
        } catch (Exception ex) {
            log.trace("Ignoring transient SSE failure for '{}': {}", resource.getName(), ex.getMessage());
        }
    }

    private Map<String, MonitoredResource> existingByTarget(ResourceGroup group) {
        Map<String, MonitoredResource> map = new HashMap<>();
        for (MonitoredResource resource : resourceRepository
                .findByGroups_IdAndResourceType(group.getId(), ResourceType.LITELLM_MODEL)) {
            if (resource.getTarget() != null) {
                map.put(resource.getTarget().trim().toLowerCase(Locale.ROOT), resource);
            }
        }
        return map;
    }

    // ── Parsing ─────────────────────────────────────────────────────────────

    /**
     * Parses a LiteLLM {@code /health} response. Model names that occur more than once (several
     * deployments behind the same model) are disambiguated with their api base.
     */
    List<ModelHealth> parseHealth(String body) throws Exception {
        return parseHealth(body, List.of());
    }

    /**
     * Like {@link #parseHealth(String)}, but lists the configured model names / aliases from
     * {@code /model/info}. {@code /health} only reports the underlying provider model
     * (e.g. {@code hosted_vllm/gemma}); such an entry is replaced by the alias (e.g. {@code gemma})
     * and only kept if no name is configured for it. An alias inherits the health of the
     * deployment it routes to.
     */
    List<ModelHealth> parseHealth(String body, List<Deployment> deployments) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        JsonNode healthy = root.path("healthy_endpoints");
        JsonNode unhealthy = root.path("unhealthy_endpoints");
        if (!healthy.isArray() && !unhealthy.isArray()) {
            throw new IllegalStateException(
                    "Unexpected response from LiteLLM health endpoint (no healthy_endpoints / unhealthy_endpoints)");
        }

        List<ModelHealth> raw = new ArrayList<>();
        if (healthy.isArray()) {
            for (JsonNode node : healthy) {
                ModelHealth model = toModel(node, true);
                if (model != null) raw.add(model);
            }
        }
        if (unhealthy.isArray()) {
            for (JsonNode node : unhealthy) {
                ModelHealth model = toModel(node, false);
                if (model != null) raw.add(model);
            }
        }

        List<ModelHealth> aliases = aliasesFor(raw, deployments);
        raw.removeIf(h -> isReplacedByAlias(h, deployments));
        raw.addAll(aliases);

        Map<String, Integer> nameCounts = new HashMap<>();
        raw.forEach(m -> nameCounts.merge(m.name().toLowerCase(Locale.ROOT), 1, Integer::sum));

        List<ModelHealth> result = new ArrayList<>();
        for (ModelHealth m : raw) {
            boolean ambiguous = nameCounts.get(m.name().toLowerCase(Locale.ROOT)) > 1
                    && m.apiBase() != null && !m.apiBase().isBlank();
            result.add(ambiguous
                    ? new ModelHealth(m.name() + " (" + m.apiBase() + ")", m.apiBase(), m.healthy(), m.message(), m.model())
                    : m);
        }
        result.sort(Comparator.comparing(m -> m.name().toLowerCase(Locale.ROOT)));
        return result;
    }

    /** Entries for deployment names that /health did not report under that name. */
    private static List<ModelHealth> aliasesFor(List<ModelHealth> health, List<Deployment> deployments) {
        Set<String> known = new HashSet<>();
        health.forEach(h -> known.add(h.name().toLowerCase(Locale.ROOT)));
        List<ModelHealth> extra = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Deployment d : deployments) {
            if (d.model() == null) continue;
            if (!seen.add((d.name() + "|" + d.model() + "|" + d.apiBase()).toLowerCase(Locale.ROOT))) continue;
            if (known.contains(d.name().toLowerCase(Locale.ROOT)) && !isAliasOf(d, health)) continue;
            List<ModelHealth> matches = health.stream().filter(h -> routesTo(d, h)).toList();
            if (matches.isEmpty()) continue; // not covered by /health -> status unknown
            ModelHealth bad = matches.stream().filter(h -> !h.healthy()).findFirst().orElse(null);
            extra.add(new ModelHealth(d.name(), d.apiBase() != null ? d.apiBase() : matches.get(0).apiBase(),
                    bad == null, bad == null ? "Healthy" : bad.message(), d.model()));
        }
        return extra;
    }

    /** True if the entry is only known under its provider model, but has configured names. */
    private static boolean isReplacedByAlias(ModelHealth h, List<Deployment> deployments) {
        List<Deployment> covering = deployments.stream().filter(d -> routesTo(d, h)).toList();
        return !covering.isEmpty() && covering.stream().noneMatch(d -> d.name().equalsIgnoreCase(h.name()));
    }

    private static boolean routesTo(Deployment d, ModelHealth h) {
        return h.model() != null && h.model().equalsIgnoreCase(d.model())
                && (blank(d.apiBase()) || blank(h.apiBase()) || d.apiBase().equalsIgnoreCase(h.apiBase()));
    }

    private static boolean isAliasOf(Deployment d, List<ModelHealth> health) {
        // A health entry that already carries the alias name (model_name) needs no extra entry.
        return health.stream().noneMatch(h -> h.name().equalsIgnoreCase(d.name())
                && (blank(h.apiBase()) || blank(d.apiBase()) || h.apiBase().equalsIgnoreCase(d.apiBase())));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** Parses {@code /model/info}. */
    List<Deployment> parseModelInfo(String body) throws Exception {
        List<Deployment> result = new ArrayList<>();
        JsonNode data = objectMapper.readTree(body).path("data");
        if (!data.isArray()) return result;
        for (JsonNode node : data) {
            String name = text(node, "model_name");
            JsonNode params = node.path("litellm_params");
            String model = text(params, "model");
            if (name != null && model != null) {
                result.add(new Deployment(name, model, text(params, "api_base")));
            }
        }
        return result;
    }

    /** Best effort: without access to /model/info only the models from /health are shown. */
    private List<Deployment> fetchDeployments(String baseUrl, ResourceDiscovery discovery) {
        try {
            HttpResponse<String> response = send(baseUrl, "/model/info", discovery);
            if (response.statusCode() == 200) {
                return parseModelInfo(response.body());
            }
            log.debug("LiteLLM /model/info returned HTTP {}; aliases will not be listed", response.statusCode());
        } catch (Exception ex) {
            log.debug("LiteLLM /model/info unavailable ({}); aliases will not be listed", ex.getMessage());
        }
        return List.of();
    }

    private ModelHealth toModel(JsonNode node, boolean healthy) {
        String name = text(node, "model_name");
        if (name == null) name = text(node, "model");
        if (name == null) return null;
        String apiBase = text(node, "api_base");
        String message = healthy ? "Healthy" : firstNonBlank(text(node, "error"), "Reported unhealthy by LiteLLM");
        return new ModelHealth(name, apiBase, healthy, message, text(node, "model"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        String text = value.asText(null);
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    private static String truncate(String message) {
        if (message == null || message.length() <= MAX_MESSAGE_LENGTH) return message;
        return message.substring(0, MAX_MESSAGE_LENGTH) + "…";
    }

    private static String targetFor(String baseUrl, ModelHealth model) {
        return baseUrl + "#" + model.name();
    }

    static String normalizeBaseUrl(String target) {
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("LiteLLM URL is required");
        }
        String normalized = target.trim();
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            normalized = "https://" + normalized;
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.toLowerCase(Locale.ROOT).endsWith("/health")) {
            normalized = normalized.substring(0, normalized.length() - "/health".length());
        }
        return normalized;
    }

    // ── HTTP ────────────────────────────────────────────────────────────────

    private HttpResponse<String> fetchHealth(String baseUrl, ResourceDiscovery discovery) throws Exception {
        return send(baseUrl, "/health", discovery);
    }

    private HttpResponse<String> send(String baseUrl, String path, ResourceDiscovery discovery) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(HEALTH_TIMEOUT)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .GET();

        Optional<DiscoveryServiceAuth> auth = resourceDiscoveryManagementService.findMatchingAuth(baseUrl, SERVICE_TYPE);
        auth.map(DiscoveryServiceAuth::getPassword)
                .filter(token -> !token.isBlank())
                .ifPresent(token -> request.header("Authorization", "Bearer " + token.trim()));

        return buildClient(baseUrl, discovery.isSkipTls()).send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpClient buildClient(String target, boolean skipTls) throws Exception {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL);

        proxySettingsService.resolveHttpProxyForTarget(target).ifPresent(endpoint -> {
            builder.proxy(ProxySelector.of(InetSocketAddress.createUnresolved(endpoint.host(), endpoint.port())));
            if (endpoint.hasCredentials()) {
                builder.authenticator(new Authenticator() {
                    @Override
                    protected PasswordAuthentication getPasswordAuthentication() {
                        return new PasswordAuthentication(endpoint.username(), endpoint.password().toCharArray());
                    }
                });
            }
        });

        if (skipTls) {
            TrustManager[] trustAll = {new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustAll, new SecureRandom());
            SSLParameters parameters = new SSLParameters();
            parameters.setEndpointIdentificationAlgorithm(null);
            builder.sslContext(sslContext).sslParameters(parameters);
        } else {
            trustedCertificateService.applyTo(builder);
        }
        return builder.build();
    }
}
