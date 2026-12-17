package tech.wenisch.kairos.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

class KubernetesServiceSyncServiceTest {

    private final KubernetesServiceSyncService service =
            new KubernetesServiceSyncService(null, null, null, null, null, null, null, null);
    private final ObjectMapper mapper = new ObjectMapper();

    private List<ClusterHostSyncService.Host> parse(String json) throws Exception {
        return service.parseHosts(mapper.readTree(json));
    }

    @Test
    void usesTheInClusterNameAndSkipsPortsThatAreNotWebPorts() throws Exception {
        assertEquals(List.of(new ClusterHostSyncService.Host("web", "http://web.shop.svc:8080", false)),
                parse("""
                        {"metadata":{"name":"web","namespace":"shop"},
                         "spec":{"clusterIP":"10.0.0.1","ports":[
                           {"port":8080,"protocol":"TCP"},{"port":5432,"protocol":"TCP"},{"port":53,"protocol":"UDP"}]}}
                        """));
    }

    @Test
    void detectsHttpsAndOmitsDefaultPorts() throws Exception {
        assertEquals(List.of(
                new ClusterHostSyncService.Host("api (80)", "http://api.shop.svc", true),
                new ClusterHostSyncService.Host("api (443)", "https://api.shop.svc", true)),
                parse("""
                        {"metadata":{"name":"api","namespace":"shop","annotations":{"kairos.wenisch.tech/scrape":"true"}},
                         "spec":{"clusterIP":"10.0.0.2","ports":[{"port":80},{"port":443}]}}
                        """));
    }

    @Test
    void annotationsChoosePortSchemeAndPath() throws Exception {
        assertEquals(List.of(new ClusterHostSyncService.Host("db", "https://db.data.svc:9000/healthz", false)),
                parse("""
                        {"metadata":{"name":"db","namespace":"data","annotations":{
                           "kairos.wenisch.tech/port":"metrics","kairos.wenisch.tech/scheme":"https",
                           "kairos.wenisch.tech/path":"healthz"}},
                         "spec":{"clusterIP":"10.0.0.3","ports":[{"port":5432},{"name":"metrics","port":9000}]}}
                        """));
    }

    @Test
    void skipsHeadlessAndExternalNameServices() throws Exception {
        assertTrue(parse("""
                {"metadata":{"name":"h","namespace":"x"},"spec":{"clusterIP":"None","ports":[{"port":80}]}}
                """).isEmpty());
        assertTrue(parse("""
                {"metadata":{"name":"e","namespace":"x"},"spec":{"type":"ExternalName","ports":[{"port":80}]}}
                """).isEmpty());
    }
}
