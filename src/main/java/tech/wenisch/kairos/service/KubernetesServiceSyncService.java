package tech.wenisch.kairos.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;
import tools.jackson.databind.JsonNode;

/**
 * Discovers the HTTP(S) ports of the {@code Service} objects of all accessible Kubernetes
 * namespaces. The URLs use the in-cluster DNS name ({@code name.namespace.svc}), so Kairos has
 * to run inside the cluster (or otherwise resolve it) to reach them.
 */
@Service
public class KubernetesServiceSyncService extends ClusterHostSyncService {

    static final String PORT_ANNOTATION = "kairos.wenisch.tech/port";
    static final String SCHEME_ANNOTATION = "kairos.wenisch.tech/scheme";
    static final String PATH_ANNOTATION = "kairos.wenisch.tech/path";

    /** Ports that are assumed to speak HTTP when the Service gives no hint. */
    private static final Set<Integer> WELL_KNOWN_HTTP_PORTS = Set.of(80, 443, 3000, 8000, 8080, 8081, 8443, 8888);
    private static final Set<Integer> HTTPS_PORTS = Set.of(443, 8443);

    public KubernetesServiceSyncService(
            ResourceService resourceService,
            ResourceDiscoveryManagementService resourceDiscoveryManagementService,
            MonitoredResourceRepository resourceRepository,
            ResourceGroupRepository resourceGroupRepository,
            ResourceStatusStreamService resourceStatusStreamService,
            HttpCheckService httpCheckService,
            ProxySettingsService proxySettingsService,
            TrustedCertificateService trustedCertificateService) {
        super(resourceService, resourceDiscoveryManagementService, resourceRepository, resourceGroupRepository,
                resourceStatusStreamService, httpCheckService, proxySettingsService, trustedCertificateService);
    }

    @Override
    protected String serviceType() {
        return "KUBERNETES_SERVICE";
    }

    @Override
    protected String label() {
        return "Kubernetes service";
    }

    @Override
    protected List<String> namespaceListUrls(String apiUrl) {
        return List.of(apiUrl + "/api/v1/namespaces");
    }

    @Override
    protected String hostListUrl(String apiUrl, String namespace) {
        return apiUrl + "/api/v1/namespaces/" + namespace + "/services";
    }

    /**
     * One entry per web port of a Service. Headless and {@code ExternalName} services are
     * skipped (no stable address to check). A port counts as web port if the annotation
     * {@value #PORT_ANNOTATION} names it, or else if its {@code appProtocol} or name says
     * http(s), or it is a well-known web port.
     */
    @Override
    protected List<Host> parseHosts(JsonNode service) {
        String name = service.path("metadata").path("name").asText(null);
        String namespace = service.path("metadata").path("namespace").asText(null);
        if (name == null || name.isBlank() || namespace == null || namespace.isBlank()) {
            return List.of();
        }
        JsonNode spec = service.path("spec");
        String type = spec.path("type").asText("ClusterIP");
        String clusterIp = spec.path("clusterIP").asText("");
        if ("ExternalName".equals(type) || "None".equals(clusterIp)) {
            return List.of();
        }

        JsonNode annotations = service.path("metadata").path("annotations");
        String portHint = annotations.path(PORT_ANNOTATION).asText("").trim();
        String schemeHint = annotations.path(SCHEME_ANNOTATION).asText("").trim().toLowerCase(Locale.ROOT);
        String path = normalizePath(annotations.path(PATH_ANNOTATION).asText(""));

        List<JsonNode> selected = new ArrayList<>();
        for (JsonNode port : spec.path("ports")) {
            if (!"TCP".equalsIgnoreCase(port.path("protocol").asText("TCP"))) {
                continue;
            }
            boolean match = portHint.isEmpty() ? isWebPort(port) : matchesHint(port, portHint);
            if (match) {
                selected.add(port);
            }
        }

        List<Host> result = new ArrayList<>();
        for (JsonNode port : selected) {
            int number = port.path("port").asInt();
            String scheme = schemeHint.equals("http") || schemeHint.equals("https") ? schemeHint : schemeOf(port);
            boolean defaultPort = number == ("https".equals(scheme) ? 443 : 80);
            String url = scheme + "://" + name + "." + namespace + ".svc" + (defaultPort ? "" : ":" + number) + path;
            String hostName = selected.size() == 1 ? name : name + " (" + number + ")";
            result.add(new Host(hostName, url, isScrapeAnnotated(service)));
        }
        return result;
    }

    private static boolean matchesHint(JsonNode port, String hint) {
        return hint.equals(String.valueOf(port.path("port").asInt()))
                || hint.equalsIgnoreCase(port.path("name").asText(""));
    }

    private static boolean isWebPort(JsonNode port) {
        String appProtocol = port.path("appProtocol").asText("").toLowerCase(Locale.ROOT);
        String portName = port.path("name").asText("").toLowerCase(Locale.ROOT);
        return appProtocol.equals("http") || appProtocol.equals("https") || appProtocol.equals("kubernetes.io/h2c")
                || portName.startsWith("http") || portName.equals("web")
                || WELL_KNOWN_HTTP_PORTS.contains(port.path("port").asInt());
    }

    private static String schemeOf(JsonNode port) {
        String appProtocol = port.path("appProtocol").asText("").toLowerCase(Locale.ROOT);
        String portName = port.path("name").asText("").toLowerCase(Locale.ROOT);
        if (appProtocol.equals("https") || portName.startsWith("https")
                || HTTPS_PORTS.contains(port.path("port").asInt())) {
            return "https";
        }
        return "http";
    }

    private static String normalizePath(String path) {
        String trimmed = path == null ? "" : path.trim();
        if (trimmed.isEmpty() || trimmed.equals("/")) {
            return "";
        }
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }
}
