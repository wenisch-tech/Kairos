package tech.wenisch.kairos.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;
import tools.jackson.databind.JsonNode;

/** Discovers the ingresses of all accessible Kubernetes namespaces. */
@Service
public class KubernetesIngressSyncService extends ClusterHostSyncService {

    public KubernetesIngressSyncService(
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
        return "KUBERNETES_INGRESS";
    }

    @Override
    protected String label() {
        return "Kubernetes ingress";
    }

    @Override
    protected List<String> namespaceListUrls(String apiUrl) {
        return List.of(apiUrl + "/api/v1/namespaces");
    }

    @Override
    protected String hostListUrl(String apiUrl, String namespace) {
        return apiUrl + "/apis/networking.k8s.io/v1/namespaces/" + namespace + "/ingresses";
    }

    /**
     * One entry per distinct rule host. Rules without a host and wildcard hosts are skipped,
     * as there is no URL to check. A host listed under {@code spec.tls} is checked via https.
     */
    @Override
    protected List<Host> parseHosts(JsonNode ingress) {
        String name = ingress.path("metadata").path("name").asText(null);
        if (name == null || name.isBlank()) {
            return List.of();
        }
        Set<String> hosts = new LinkedHashSet<>();
        for (JsonNode rule : ingress.path("spec").path("rules")) {
            String host = rule.path("host").asText("");
            if (!host.isBlank() && !host.startsWith("*")) {
                hosts.add(host);
            }
        }
        List<Host> result = new ArrayList<>();
        for (String host : hosts) {
            String url = (usesTls(ingress, host) ? "https://" : "http://") + host;
            String hostName = hosts.size() == 1 ? name : name + " (" + host + ")";
            result.add(new Host(hostName, url, isScrapeAnnotated(ingress)));
        }
        return result;
    }

    private static boolean usesTls(JsonNode ingress, String host) {
        for (JsonNode tls : ingress.path("spec").path("tls")) {
            JsonNode tlsHosts = tls.path("hosts");
            if (tlsHosts.isEmpty()) {
                return true; // TLS entry without hosts applies to the whole ingress
            }
            for (JsonNode tlsHost : tlsHosts) {
                String pattern = tlsHost.asText("");
                if (pattern.equalsIgnoreCase(host)
                        || (pattern.startsWith("*.") && host.indexOf('.') > 0
                        && pattern.substring(1).equalsIgnoreCase(host.substring(host.indexOf('.'))))) {
                    return true;
                }
            }
        }
        return false;
    }
}
