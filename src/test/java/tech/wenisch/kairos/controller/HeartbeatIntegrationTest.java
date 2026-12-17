package tech.wenisch.kairos.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.service.ResourceService;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HeartbeatIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private MonitoredResourceRepository resources;
    @Autowired private ResourceService resourceService;

    private MonitoredResource heartbeatResource(boolean active) {
        return resourceService.save(MonitoredResource.builder()
                .name("nightly backup").resourceType(ResourceType.HEARTBEAT).target("").active(active).build());
    }

    @Test
    void savingAHeartbeatResourceCreatesATokenAndLabel() {
        MonitoredResource saved = heartbeatResource(false);
        assertThat(saved.getHeartbeatToken()).hasSizeGreaterThanOrEqualTo(43);
        assertThat(saved.getTarget()).startsWith("heartbeat:").doesNotContain(saved.getHeartbeatToken());
    }

    @Test
    void anonymousCallsWithAValidTokenAreRecordedWithGetAndPost() throws Exception {
        MonitoredResource saved = heartbeatResource(true);
        assertThat(saved.getLastHeartbeatAt()).isNull();

        mvc.perform(get("/api/heartbeat/" + saved.getHeartbeatToken())).andExpect(status().isOk());
        assertThat(resources.findById(saved.getId()).orElseThrow().getLastHeartbeatAt()).isNotNull();

        mvc.perform(post("/api/heartbeat/" + saved.getHeartbeatToken())).andExpect(status().isOk());
    }

    @Test
    void unknownTokensGetNotFoundButPausedResourcesStillAcceptPings() throws Exception {
        MonitoredResource paused = heartbeatResource(false);
        mvc.perform(get("/api/heartbeat/not-a-real-token")).andExpect(status().isNotFound());
        mvc.perform(get("/api/heartbeat/" + paused.getHeartbeatToken())).andExpect(status().isOk());
        assertThat(resources.findById(paused.getId()).orElseThrow().getLastHeartbeatAt()).isNotNull();
    }

    @Test
    void tokenIsNotLeakedThroughTheApiResponseOrPublicPages() throws Exception {
        MonitoredResource saved = heartbeatResource(true);
        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(content().string(not(containsString(saved.getHeartbeatToken()))));
        assertThat(new tools.jackson.databind.json.JsonMapper().writeValueAsString(saved))
                .doesNotContain(saved.getHeartbeatToken());
    }

    @Test
    void adminSeesThePushUrlAndCanReplaceIt() throws Exception {
        MonitoredResource saved = heartbeatResource(false);
        String oldToken = saved.getHeartbeatToken();

        mvc.perform(get("/admin/resources/edit/" + saved.getId()).with(user("a@example.com").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/api/heartbeat/" + oldToken)))
                .andExpect(content().string(containsString("name=\"heartbeatIntervalSeconds\"")))
                .andExpect(content().string(containsString("name=\"dnsExpectedValue\"")));

        mvc.perform(post("/admin/resources/heartbeat-token/" + saved.getId()).with(user("a@example.com").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/admin/resources/edit/" + saved.getId()));
        assertThat(resources.findById(saved.getId()).orElseThrow().getHeartbeatToken()).isNotEqualTo(oldToken);
    }

    @Test
    void adminCanCreateHeartbeatPingAndDnsResourcesWithoutATargetForHeartbeat() throws Exception {
        mvc.perform(post("/admin/resources/add").with(user("a@example.com").roles("ADMIN")).with(csrf())
                        .param("name", "cron-x").param("resourceType", "HEARTBEAT"))
                .andExpect(redirectedUrl("/admin/resources"));
        assertThat(resources.findAll()).anyMatch(r -> "cron-x".equals(r.getName()) && r.getHeartbeatToken() != null);

        mvc.perform(post("/admin/resources/add").with(user("a@example.com").roles("ADMIN")).with(csrf())
                        .param("name", "no-target").param("resourceType", "PING"))
                .andExpect(redirectedUrl("/admin/resources"));
        assertThat(resources.findAll()).noneMatch(r -> "no-target".equals(r.getName()));
    }

    @Test
    void anonymousVisitorsCannotSubmitHeartbeatResources() throws Exception {
        mvc.perform(post("/resources/submit").with(csrf())
                        .param("name", "sneaky").param("resourceType", "HEARTBEAT").param("target", "x"))
                .andExpect(redirectedUrl("/"));
        assertThat(resources.findAll()).noneMatch(r -> "sneaky".equals(r.getName()));
    }
}
