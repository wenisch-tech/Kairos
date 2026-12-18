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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DashboardViewsIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ResourceTypeConfigRepository configRepository;
    @Autowired
    private MonitoredResourceRepository resourceRepository;

    private String savedDefault;
    private String savedEnabled;
    private MonitoredResource resource;

    @BeforeEach
    void setUp() {
        snapshotConfigs();
        ResourceTypeConfig config = config();
        savedDefault = config.getDashboardDefaultView();
        savedEnabled = config.getDashboardEnabledViews();
        resource = resourceRepository.save(MonitoredResource.builder()
                .name("Views probe").resourceType(ResourceType.HTTP).target("https://example.invalid").active(true).createdAt(java.time.LocalDateTime.now()).build());
    }

    @AfterEach
    void tearDown() {
        restoreConfigs();
        ResourceTypeConfig config = config();
        config.setDashboardDefaultView(savedDefault);
        config.setDashboardEnabledViews(savedEnabled);
        configRepository.save(config);
        resourceRepository.delete(resource);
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

    private ResourceTypeConfig config() {
        return configRepository.findAll().stream().findFirst()
                .orElseGet(() -> configRepository.save(ResourceTypeConfig.builder().build()));
    }

    private void save(String defaultView, String... views) throws Exception {
        var req = post("/admin/settings").with(user("a@example.com").roles("ADMIN")).with(csrf())
                .param("dashboardDefaultView", defaultView);
        for (String v : views) {
            req = req.param("dashboardEnabledViews", v);
        }
        mvc.perform(req).andExpect(status().is3xxRedirection());
    }

    @Test
    void settingsPersistDefaultAndEnabledViews() throws Exception {
        save("ledger", "ledger", "recorder");
        assertThat(config().getDashboardDefaultView()).isEqualTo("ledger");
        assertThat(config().getDashboardEnabledViews()).isEqualTo("ledger,recorder");
    }

    @Test
    void theSubmittedOrderDecidesTheOrderOfTheViewButtons() throws Exception {
        save("auto", "grouplog", "timeline", "ledger");
        var body = mvc.perform(get("/").with(user("u@example.com").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body.indexOf("data-view-mode=\"grouplog\""))
                .isLessThan(body.indexOf("data-view-mode=\"timeline\""));
        assertThat(body.indexOf("data-view-mode=\"timeline\""))
                .isLessThan(body.indexOf("data-view-mode=\"ledger\""));
    }

    @Test
    void settingsRejectEmptySelectionAndDefaultThatIsNotEnabled() throws Exception {
        save("ledger", "ledger");
        mvc.perform(post("/admin/settings").with(user("a@example.com").roles("ADMIN")).with(csrf())
                .param("dashboardDefaultView", "auto"))
                .andExpect(flash().attributeExists("errorMessage"));
        mvc.perform(post("/admin/settings").with(user("a@example.com").roles("ADMIN")).with(csrf())
                .param("dashboardDefaultView", "cards").param("dashboardEnabledViews", "ledger"))
                .andExpect(flash().attributeExists("errorMessage"));
        assertThat(config().getDashboardEnabledViews()).isEqualTo("ledger");
        assertThat(config().getDashboardDefaultView()).isEqualTo("ledger");
    }

    @Test
    void visitorsOnlySeeEnabledViewsAndAdminsSeeAll() throws Exception {
        save("ledger", "ledger", "grouplog");
        mvc.perform(get("/").with(user("u@example.com").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-view-mode=\"ledger\"")))
                .andExpect(content().string(containsString("data-view=\"ledger\"")))
                .andExpect(content().string(containsString("data-view=\"grouplog\"")))
                .andExpect(content().string(containsString("data-initial-view-mode=\"ledger\"")))
                .andExpect(content().string(not(containsString("data-view-mode=\"recorder\""))))
                .andExpect(content().string(not(containsString("data-view=\"recorder\""))))
                .andExpect(content().string(not(containsString("data-view-mode=\"timeline\""))))
                .andExpect(content().string(not(containsString("data-view=\"timeline\""))));
        mvc.perform(get("/").with(user("a@example.com").roles("ADMIN")))
                .andExpect(content().string(containsString("data-view-mode=\"recorder\"")))
                .andExpect(content().string(containsString("data-view-mode=\"timeline\"")))
                .andExpect(content().string(containsString("data-initial-view-mode=\"ledger\"")));
    }

    @Test
    void recorderViewRendersGroupSkeletonForEachResource() throws Exception {
        save("recorder", "recorder", "timeline");
        mvc.perform(get("/").with(user("u@example.com").roles("USER")))
                .andExpect(content().string(containsString("data-role=\"recorder-chart\"")))
                .andExpect(content().string(containsString("Views probe")));
    }
}
