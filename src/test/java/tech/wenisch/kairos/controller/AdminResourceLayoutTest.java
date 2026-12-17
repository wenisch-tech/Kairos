package tech.wenisch.kairos.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.service.ResourceGroupService;
import tech.wenisch.kairos.service.ResourceService;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AdminResourceLayoutTest {

    @Autowired MockMvc mvc;
    @Autowired ResourceService resources;
    @Autowired ResourceGroupService groups;

    private MonitoredResource resource(String name) {
        return resources.save(MonitoredResource.builder().name(name).resourceType(ResourceType.TCP)
                .target(name + ":80").active(true).build());
    }

    private ResourceGroup group(String name) {
        return groups.save(ResourceGroup.builder().name(name).displayOrder(0).build());
    }

    private List<String> groupNames(Long resourceId) {
        return resources.findById(resourceId).orElseThrow().getGroups().stream().map(ResourceGroup::getName).sorted().toList();
    }

    @Test
    void arrangeMovesResourcesBetweenGroupsAndStoresTheOrder() throws Exception {
        ResourceGroup a = group("A");
        ResourceGroup b = group("B");
        MonitoredResource r1 = resource("r1");
        MonitoredResource r2 = resource("r2");
        r1.getGroups().add(a);
        resources.save(r1);

        // r1 moves from A to B (behind r2), r2 is added to B.
        mvc.perform(post("/admin/resources/arrange").with(user("a@example.com").roles("ADMIN")).with(csrf())
                        .param("arrangement", "ungrouped:;" + a.getId() + ":;" + b.getId() + ":" + r2.getId() + "," + r1.getId()))
                .andExpect(status().is3xxRedirection());

        assertThat(groupNames(r1.getId())).containsExactly("B");
        assertThat(groupNames(r2.getId())).containsExactly("B");
        assertThat(resources.findById(r2.getId()).orElseThrow().getDisplayOrder()).isLessThan(
                resources.findById(r1.getId()).orElseThrow().getDisplayOrder());

        // Listing a resource under "ungrouped" clears its groups.
        mvc.perform(post("/admin/resources/arrange").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("arrangement", "ungrouped:" + r1.getId()))
                .andExpect(status().is3xxRedirection());
        assertThat(groupNames(r1.getId())).isEmpty();
        assertThat(groupNames(r2.getId())).containsExactly("B");
    }

    @Test
    void arrangeIgnoresGarbageAndUnknownIds() throws Exception {
        MonitoredResource r = resource("keep");
        mvc.perform(post("/admin/resources/arrange").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("arrangement", "x:1,2;99999:" + r.getId() + ";ungrouped:abc,424242"))
                .andExpect(status().is3xxRedirection());
        assertThat(resources.findById(r.getId())).isPresent();
    }

    @Test
    void bulkActionsChangeGroupsAndPauseState() throws Exception {
        ResourceGroup a = group("A2");
        ResourceGroup b = group("B2");
        MonitoredResource r1 = resource("b1");
        MonitoredResource r2 = resource("b2");

        mvc.perform(post("/admin/resources/bulk").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("action", "add-to-group")
                .param("groupId", a.getId().toString())
                .param("resourceIds", r1.getId().toString(), r2.getId().toString())).andExpect(status().is3xxRedirection());
        assertThat(groupNames(r1.getId())).containsExactly("A2");

        mvc.perform(post("/admin/resources/bulk").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("action", "move-to-group")
                .param("groupId", b.getId().toString())
                .param("resourceIds", r1.getId().toString())).andExpect(status().is3xxRedirection());
        assertThat(groupNames(r1.getId())).containsExactly("B2");
        assertThat(groupNames(r2.getId())).containsExactly("A2");

        mvc.perform(post("/admin/resources/bulk").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("action", "pause")
                .param("resourceIds", r1.getId().toString())).andExpect(status().is3xxRedirection());
        assertThat(resources.findById(r1.getId()).orElseThrow().isActive()).isFalse();
        mvc.perform(post("/admin/resources/bulk").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("action", "resume")
                .param("resourceIds", r1.getId().toString())).andExpect(status().is3xxRedirection());
        assertThat(resources.findById(r1.getId()).orElseThrow().isActive()).isTrue();

        mvc.perform(post("/admin/resources/bulk").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("action", "ungroup")
                .param("resourceIds", r1.getId().toString(), r2.getId().toString())).andExpect(status().is3xxRedirection());
        assertThat(groupNames(r2.getId())).isEmpty();

        mvc.perform(post("/admin/resources/bulk").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("action", "delete")
                .param("resourceIds", r2.getId().toString())).andExpect(status().is3xxRedirection());
        assertThat(resources.findById(r2.getId())).isEmpty();
    }

    @Test
    void bulkRejectsMissingSelectionOrGroup() throws Exception {
        MonitoredResource r = resource("x");
        mvc.perform(post("/admin/resources/bulk").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("action", "pause")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/admin/resources/bulk").with(user("a@example.com").roles("ADMIN")).with(csrf()).param("action", "add-to-group")
                .param("resourceIds", r.getId().toString())).andExpect(status().is3xxRedirection());
        assertThat(groupNames(r.getId())).isEmpty();
    }
}
