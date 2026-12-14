package tech.wenisch.kairos.service;

import java.util.List;

import org.springframework.stereotype.Service;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;
import tools.jackson.databind.JsonNode;

/** Discovers the routes of all accessible OpenShift projects. */
@Service
public class OpenshiftRouteSyncService extends ClusterHostSyncService {

    public OpenshiftRouteSyncService(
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
        return "OPENSHIFT_ROUTE";
    }

    @Override
    protected String label() {
        return "OpenShift route";
    }

    @Override
    protected List<String> namespaceListUrls(String apiUrl) {
        return List.of(apiUrl + "/apis/project.openshift.io/v1/projects", apiUrl + "/api/v1/namespaces");
    }

    @Override
    protected String hostListUrl(String apiUrl, String namespace) {
        return apiUrl + "/apis/route.openshift.io/v1/namespaces/" + namespace + "/routes";
    }

    @Override
    protected List<Host> parseHosts(JsonNode route) {
        String name = route.path("metadata").path("name").asText(null);
        String host = route.path("status").path("ingress").path(0).path("host").asText(null);
        if (name == null || name.isBlank() || host == null || host.isBlank()) {
            return List.of();
        }
        String scheme = route.path("spec").path("tls").isMissingNode() ? "http" : "https";
        int port = route.path("spec").path("port").path("targetPort").asInt(80);
        boolean defaultPort = port == 80 || ("https".equals(scheme) && port == 443);
        String url = scheme + "://" + host + (defaultPort ? "" : ":" + port);
        return List.of(new Host(name, url, isScrapeAnnotated(route)));
    }
}
