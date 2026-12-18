package tech.wenisch.kairos.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.test.context.ActiveProfiles("test")
class LatencyThresholdIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ResourceTypeConfigRepository configRepository;
    @Autowired MonitoredResourceRepository resourceRepository;

    @BeforeEach
    void snapshot() {
        snapshotConfigs();
    }

    @AfterEach
    void restore() {
        restoreConfigs();
    }

    private java.util.Map<Long, ResourceTypeConfig> configSnapshot;

    /** The settings form rewrites every column of every row, so put the whole table back afterwards. */
    private void snapshotConfigs() {
        configSnapshot = new java.util.HashMap<>();
        for (ResourceTypeConfig config : configRepository.findAll()) {
            ResourceTypeConfig copy = new ResourceTypeConfig();
            org.springframework.beans.BeanUtils.copyProperties(config, copy, "authentications");
            configSnapshot.put(config.getId(), copy);
        }
    }

    private void restoreConfigs() {
        for (ResourceTypeConfig config : configRepository.findAll()) {
            ResourceTypeConfig saved = configSnapshot.get(config.getId());
            if (saved != null) {
                org.springframework.beans.BeanUtils.copyProperties(saved, config, "authentications");
                configRepository.save(config);
            }
        }
    }

    private ResourceTypeConfig httpConfig() {
        return configRepository.findByTypeName("HTTP").orElseThrow();
    }

    @Test
    void thresholdIsStoredPerTypeAndClamped() throws Exception {
        Long id = httpConfig().getId();
        mvc.perform(post("/admin/resource-types/update").with(user("a@example.com").roles("ADMIN")).with(csrf())
                .param("id", String.valueOf(id)).param("checkIntervalMinutes", "1").param("parallelism", "1")
                .param("latencyThresholdMs", "750")).andExpect(status().is3xxRedirection());
        assertThat(httpConfig().getLatencyThresholdMs()).isEqualTo(750);
        assertThat(configRepository.findByTypeName("TCP").orElseThrow().getLatencyThresholdMs()).isZero();

        mvc.perform(post("/admin/resource-types/update").with(user("a@example.com").roles("ADMIN")).with(csrf())
                .param("id", String.valueOf(id)).param("checkIntervalMinutes", "1").param("parallelism", "1")
                .param("latencyThresholdMs", "-5")).andExpect(status().is3xxRedirection());
        assertThat(httpConfig().getLatencyThresholdMs()).isZero();
    }

    @Test
    void styleIsAGlobalSettingAndUnknownValuesFallBackToLine() throws Exception {
        for (String style : List.of("background", "bogus")) {
            mvc.perform(post("/admin/settings").with(user("a@example.com").roles("ADMIN")).with(csrf())
                    .param("dashboardDefaultView", "auto").param("dashboardEnabledViews", "timeline")
                    .param("latencyThresholdStyle", style)).andExpect(status().is3xxRedirection());
            String expected = style.equals("bogus") ? "line" : style;
            assertThat(configRepository.findAll()).allSatisfy(c -> assertThat(c.getLatencyThresholdStyle()).isEqualTo(expected));
        }
    }

    @Test
    void dashboardCarriesTheThresholdAndStyleToTheBrowser() throws Exception {
        ResourceTypeConfig config = httpConfig();
        config.setLatencyThresholdMs(400);
        config.setLatencyThresholdStyle("background");
        configRepository.save(config);
        MonitoredResource resource = resourceRepository.save(MonitoredResource.builder()
                .name("slow-one").resourceType(ResourceType.HTTP).target("http://localhost:1")
                .active(true).createdAt(LocalDateTime.now()).build());
        try {
            mvc.perform(get("/").with(user("u@example.com").roles("USER")))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("name=\"kairos-latency-threshold-style\" content=\"background\"")))
                    .andExpect(content().string(containsString("data-latency-threshold=\"400\"")));
        } finally {
            resourceRepository.delete(resource);
        }
    }
}
