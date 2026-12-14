package tech.wenisch.kairos.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

class KubernetesIngressSyncServiceTest {

    private final KubernetesIngressSyncService service =
            new KubernetesIngressSyncService(null, null, null, null, null, null, null, null);

    @Test
    void createsOneUrlPerHostAndUsesHttpsForTlsHosts() throws Exception {
        var ingress = new ObjectMapper().readTree("""
                {"metadata":{"name":"web","annotations":{"kairos.wenisch.tech/scrape":"true"}},
                 "spec":{"tls":[{"hosts":["a.example.com"]}],
                         "rules":[{"host":"a.example.com"},{"host":"b.example.com"},
                                  {"host":"*.example.com"},{"http":{}}]}}
                """);

        assertEquals(List.of(
                new ClusterHostSyncService.Host("web (a.example.com)", "https://a.example.com", true),
                new ClusterHostSyncService.Host("web (b.example.com)", "http://b.example.com", true)),
                service.parseHosts(ingress));
    }
}
