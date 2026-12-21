package tech.wenisch.kairos.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceGroupVisibility;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NestedGroupsIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ResourceGroupRepository groupRepository;
    @Autowired
    private MonitoredResourceRepository resourceRepository;

    private ResourceGroup prod;
    private ResourceGroup eu;
    private ResourceGroup db;
    private ResourceGroup secret;
    private ResourceGroup inner;
    private final List<MonitoredResource> resources = new ArrayList<>();

    private ResourceGroup group(String name, ResourceGroup parent, ResourceGroupVisibility visibility) {
        return groupRepository.save(ResourceGroup.builder().name(name).parent(parent).visibility(visibility).build());
    }

    private MonitoredResource resource(String name, ResourceGroup group) {
        MonitoredResource resource = MonitoredResource.builder().name(name).resourceType(ResourceType.HTTP)
                .target("https://example.invalid").active(true).createdAt(LocalDateTime.now()).build();
        resource.getGroups().add(group);
        resources.add(resourceRepository.save(resource));
        return resource;
    }

    @BeforeEach
    void setUp() {
        prod = group("NgProd", null, ResourceGroupVisibility.PUBLIC);
        eu = group("NgEU", prod, ResourceGroupVisibility.PUBLIC);
        db = group("NgDB", eu, ResourceGroupVisibility.PUBLIC);
        secret = group("NgSecret", null, ResourceGroupVisibility.HIDDEN);
        inner = group("NgInner", secret, ResourceGroupVisibility.PUBLIC);
        resource("ng-eu-probe", eu);
        resource("ng-db-probe", db);
        resource("ng-inner-probe", inner);
    }

    @AfterEach
    void tearDown() {
        // Reload by id: the detached copies may still point at groups a test deleted.
        resources.forEach(r -> resourceRepository.findById(r.getId()).ifPresent(resourceRepository::delete));
        resources.clear();
        // Children first: the parent column has a foreign key.
        for (ResourceGroup g : List.of(db, eu, prod, inner, secret)) {
            groupRepository.findById(g.getId()).ifPresent(groupRepository::delete);
        }
    }

    @Test
    void landingPageNestsSubgroupsAndRollsUpTheirPath() throws Exception {
        String body = mvc.perform(get("/").with(user("u@example.com").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("NgProd")))
                .andExpect(content().string(containsString("NgEU")))
                .andExpect(content().string(containsString("NgDB")))
                .andReturn().getResponse().getContentAsString();

        // Rows of a nested group carry the chain of group ids so the live counters roll up.
        assertThat(body).contains("data-group-path=\"" + prod.getId() + "," + eu.getId() + "," + db.getId() + "\"");
        // The subgroup accordion sits inside its parent's accordion.
        assertThat(body.indexOf("group-collapse-" + prod.getId())).isLessThan(body.indexOf("group-collapse-" + eu.getId()));
        assertThat(body).contains("class=\"nested-groups\"");
    }

    @Test
    void aHiddenParentHidesItsWholeSubtree() throws Exception {
        mvc.perform(get("/").with(user("u@example.com").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("NgSecret"))))
                .andExpect(content().string(not(containsString("NgInner"))))
                .andExpect(content().string(not(containsString("ng-inner-probe"))));
        mvc.perform(get("/groups/" + inner.getId()).with(user("u@example.com").roles("USER")))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void groupPageListsSubgroupResourcesAndBreadcrumb() throws Exception {
        mvc.perform(get("/groups/" + prod.getId()).with(user("u@example.com").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ng-eu-probe")))
                .andExpect(content().string(containsString("ng-db-probe")))
                .andExpect(content().string(containsString("Subgroups:")));
        mvc.perform(get("/groups/" + eu.getId()).with(user("u@example.com").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("group-breadcrumb")))
                .andExpect(content().string(containsString("NgProd")));
    }

    @Test
    void adminCannotMoveAGroupBelowItsOwnSubgroup() throws Exception {
        mvc.perform(post("/admin/resource-groups/update/" + prod.getId())
                        .with(user("a@example.com").roles("ADMIN")).with(csrf())
                        .param("name", "NgProd").param("parentId", String.valueOf(db.getId())))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMessage"));
        assertThat(groupRepository.findById(prod.getId()).orElseThrow().getParent()).isNull();
    }

    @Test
    void adminCanNestAndDeletingAGroupMovesSubgroupsUp() throws Exception {
        mvc.perform(post("/admin/resource-groups/add").with(user("a@example.com").roles("ADMIN")).with(csrf())
                        .param("name", "NgChild").param("parentId", String.valueOf(eu.getId())))
                .andExpect(flash().attributeExists("successMessage"));
        ResourceGroup child = groupRepository.findByParent_Id(eu.getId()).stream()
                .filter(g -> g.getName().equals("NgChild")).findFirst().orElseThrow();
        try {
            mvc.perform(post("/admin/resource-groups/delete/" + eu.getId())
                            .with(user("a@example.com").roles("ADMIN")).with(csrf()))
                    .andExpect(status().is3xxRedirection());

            assertThat(groupRepository.findById(eu.getId())).isEmpty();
            assertThat(groupRepository.findById(child.getId()).orElseThrow().getParent().getId()).isEqualTo(prod.getId());
            assertThat(groupRepository.findById(db.getId()).orElseThrow().getParent().getId()).isEqualTo(prod.getId());
        } finally {
            groupRepository.findById(child.getId()).ifPresent(groupRepository::delete);
        }
    }

    @Test
    void adminPageShowsParentPickerAndIndentedSections() throws Exception {
        mvc.perform(get("/admin/resources").with(user("a@example.com").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Parent group")))
                .andExpect(content().string(containsString("NgProd / NgEU / NgDB")))
                .andExpect(content().string(containsString("data-group-depth=\"2\"")));
    }
}
