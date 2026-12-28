package tech.wenisch.kairos.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceGroupVisibility;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.OutageRepository;
import tech.wenisch.kairos.service.CheckAuditService;
import tech.wenisch.kairos.service.ResourceGroupService;
import tech.wenisch.kairos.service.ResourceService;

/** MCP read tools must not reveal resources that the REST API hides, not even to administrators. */
@SpringBootTest
@ActiveProfiles("test")
class McpVisibilityIntegrationTest {

    @Autowired
    private KairosMcpTools tools;
    @Autowired
    private ResourceService resourceService;
    @Autowired
    private ResourceGroupService resourceGroupService;
    @Autowired
    private CheckAuditService checkAuditService;
    @Autowired
    private OutageRepository outageRepository;

    private ResourceGroup hiddenGroup;
    private ResourceGroup hiddenChild;
    private ResourceGroup internalGroup;
    private MonitoredResource internal;
    private MonitoredResource hidden;
    private MonitoredResource nested;

    @BeforeEach
    void setUp() {
        hiddenGroup = resourceGroupService.save(ResourceGroup.builder()
                .name("mcp-hidden").visibility(ResourceGroupVisibility.HIDDEN).build());
        // Public by itself, but hidden because its parent is.
        hiddenChild = resourceGroupService.save(ResourceGroup.builder()
                .name("mcp-hidden-child").visibility(ResourceGroupVisibility.PUBLIC).parent(hiddenGroup).build());
        internalGroup = resourceGroupService.save(ResourceGroup.builder()
                .name("mcp-internal").visibility(ResourceGroupVisibility.AUTHENTICATED).build());
        internal = resource("mcp-internal-api", internalGroup);
        hidden = resource("mcp-secret-db", hiddenGroup);
        nested = resource("mcp-secret-nested", hiddenChild);
        for (MonitoredResource resource : List.of(internal, hidden, nested)) {
            checkAuditService.record("Scheduled", resource, "System", "AVAILABLE");
        }
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        for (MonitoredResource resource : List.of(internal, hidden, nested)) {
            resourceService.delete(resource.getId());
        }
        resourceGroupService.delete(hiddenChild.getId());
        resourceGroupService.delete(hiddenGroup.getId());
        resourceGroupService.delete(internalGroup.getId());
    }

    @Test
    void listsAndLogsLeaveOutHiddenResources() {
        assertThat(tools.listResources()).extracting(entry -> entry.get("name"))
                .contains("mcp-internal-api")
                .doesNotContain("mcp-secret-db", "mcp-secret-nested");
        assertThat(tools.getCheckAuditLog()).extracting(entry -> entry.get("resourceName"))
                .contains("mcp-internal-api")
                .doesNotContain("mcp-secret-db", "mcp-secret-nested");
    }

    @Test
    void outagesOfHiddenResourcesAreLeftOut() {
        for (MonitoredResource resource : List.of(internal, hidden, nested)) {
            openOutage(resource);
        }

        assertThat(tools.listOutages(true)).extracting(entry -> entry.get("resourceName"))
                .contains("mcp-internal-api")
                .doesNotContain("mcp-secret-db", "mcp-secret-nested");
    }

    @Test
    void askingForAHiddenResourceByIdLooksLikeItDoesNotExist() {
        for (MonitoredResource resource : List.of(hidden, nested)) {
            Map<String, Object> notFound = Map.of("error", "Resource not found with id: " + resource.getId());
            assertThat(tools.getResource(resource.getId())).isEqualTo(notFound);
            assertThat(tools.getCheckHistory(resource.getId(), null, null, null)).isEqualTo(notFound);
        }
        assertThat(tools.getResource(internal.getId())).containsEntry("name", "mcp-internal-api");
    }

    private void openOutage(MonitoredResource resource) {
        outageRepository.save(Outage.builder()
                .resource(resource).startDate(LocalDateTime.now()).active(true).build());
    }

    private MonitoredResource resource(String name, ResourceGroup group) {
        MonitoredResource resource = MonitoredResource.builder()
                .name(name)
                .resourceType(ResourceType.HTTP)
                .target("http://localhost:1/" + name)
                .active(true)
                .build();
        resource.getGroups().add(group);
        return resourceService.save(resource);
    }
}
