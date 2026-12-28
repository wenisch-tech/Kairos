package tech.wenisch.kairos.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceGroupVisibility;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.service.ResourceGroupService;
import tech.wenisch.kairos.service.ResourceService;
import tech.wenisch.kairos.service.ResourceStatusStreamService;

/** What a visitor who is not signed in can learn about resources. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AnonymousExposureIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ResourceService resourceService;
    @Autowired
    private ResourceGroupService resourceGroupService;
    @Autowired
    private ResourceStatusStreamService streamService;
    @Autowired
    private MeterRegistry meterRegistry;

    private ResourceGroup hiddenGroup;
    private ResourceGroup internalGroup;
    private MonitoredResource open;
    private MonitoredResource internal;
    private MonitoredResource hidden;

    @BeforeEach
    void setUp() {
        hiddenGroup = resourceGroupService.save(ResourceGroup.builder()
                .name("exposure-hidden").visibility(ResourceGroupVisibility.HIDDEN).build());
        internalGroup = resourceGroupService.save(ResourceGroup.builder()
                .name("exposure-internal").visibility(ResourceGroupVisibility.AUTHENTICATED).build());
        open = resource("exposure-open", null);
        internal = resource("exposure-internal-api", internalGroup);
        hidden = resource("exposure-hidden-db", hiddenGroup);
    }

    @AfterEach
    void tearDown() {
        resourceService.delete(open.getId());
        resourceService.delete(internal.getId());
        resourceService.delete(hidden.getId());
        resourceGroupService.delete(hiddenGroup.getId());
        resourceGroupService.delete(internalGroup.getId());
    }

    @Test
    void resourceListDoesNotReturnRequestHeadersOrBody() throws Exception {
        String body = mockMvc.perform(get("/api/resources"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("exposure-open").doesNotContain("secret-token", "secret-body", "requestHeaders", "requestBody");
    }

    @Test
    void statusUpdatesOnlyCoverVisibleResources() throws Exception {
        String anonymous = mockMvc.perform(get("/api/resources/status-updates"))
                .andReturn().getResponse().getContentAsString();
        String signedIn = mockMvc.perform(get("/api/resources/status-updates").with(user("someone")))
                .andReturn().getResponse().getContentAsString();

        assertSees(anonymous, List.of(open), List.of(internal, hidden));
        assertSees(signedIn, List.of(open, internal), List.of(hidden));
    }

    @Test
    void liveStreamOnlyCarriesEventsForVisibleResources() throws Exception {
        MvcResult anonymous = mockMvc.perform(get("/api/resources/stream"))
                .andExpect(request().asyncStarted()).andReturn();
        MvcResult signedIn = mockMvc.perform(get("/api/resources/stream").with(user("someone")))
                .andExpect(request().asyncStarted()).andReturn();

        streamService.publishResourceChecking(hidden);
        streamService.publishResourceChecking(internal);
        streamService.publishResourceChecking(open);

        assertSees(anonymous.getResponse().getContentAsString(), List.of(open), List.of(internal, hidden));
        assertSees(signedIn.getResponse().getContentAsString(), List.of(open, internal), List.of(hidden));
    }

    @Test
    void metricsDoNotNameResourcesThatAreNotPublic() {
        assertThat(meterRegistry.getMeters())
                .extracting(meter -> meter.getId().getTag("resource_name"))
                .contains("exposure-open", "redacted-" + internal.getId(), "redacted-" + hidden.getId())
                .doesNotContain("exposure-internal-api", "exposure-hidden-db");
    }

    private static void assertSees(String body, List<MonitoredResource> visible, List<MonitoredResource> invisible) {
        visible.forEach(resource -> assertThat(body).containsPattern(marker(resource)));
        invisible.forEach(resource -> assertThat(body).doesNotContainPattern(marker(resource)));
    }

    /** The JSON of one resource id, closed so that id 1 is not found inside id 12. */
    private static java.util.regex.Pattern marker(MonitoredResource resource) {
        return java.util.regex.Pattern.compile("\\\"resourceId\\\":" + resource.getId() + "(?!\\d)");
    }

    private MonitoredResource resource(String name, ResourceGroup group) {
        MonitoredResource resource = MonitoredResource.builder()
                .name(name)
                .resourceType(ResourceType.HTTP)
                .target("http://localhost:1/" + name)
                .requestHeaders("Authorization: Bearer secret-token")
                .requestBody("secret-body")
                .active(true)
                .build();
        if (group != null) {
            resource.getGroups().add(group);
        }
        return resourceService.save(resource);
    }
}
