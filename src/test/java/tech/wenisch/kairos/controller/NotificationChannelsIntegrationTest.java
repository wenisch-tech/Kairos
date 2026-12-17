package tech.wenisch.kairos.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalTime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationPolicy;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationProviderType;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.NotificationPolicyRepository;
import tech.wenisch.kairos.repository.NotificationProviderRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NotificationChannelsIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private NotificationProviderRepository providers;
    @Autowired private NotificationPolicyRepository policies;
    @Autowired private MonitoredResourceRepository resources;

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return user("a@example.com").roles("ADMIN");
    }

    @Test
    void providerFormOffersTheNewChannels() throws Exception {
        mvc.perform(get("/admin/notification-providers/new").with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("SLACK")))
                .andExpect(content().string(containsString("TEAMS")))
                .andExpect(content().string(containsString("TELEGRAM")))
                .andExpect(content().string(containsString("PAGERDUTY")))
                .andExpect(content().string(containsString("name=\"slackWebhookUrl\"")))
                .andExpect(content().string(containsString("name=\"telegramBotToken\"")))
                .andExpect(content().string(containsString("name=\"pagerdutyRoutingKey\"")));
    }

    @Test
    void newProviderTypesCanBeStoredAndEdited() throws Exception {
        mvc.perform(post("/admin/notification-providers/new").with(admin()).with(csrf())
                        .param("name", "ops-telegram").param("type", "TELEGRAM")
                        .param("telegramBotToken", "123:abc").param("telegramChatId", "-100"))
                .andExpect(redirectedUrl("/admin/notification-providers"));
        NotificationProvider saved = providers.findAll().stream()
                .filter(p -> "ops-telegram".equals(p.getName())).findFirst().orElseThrow();
        assertThat(saved.getType()).isEqualTo(NotificationProviderType.TELEGRAM);
        assertThat(saved.getTelegramChatId()).isEqualTo("-100");

        mvc.perform(post("/admin/notification-providers/edit/" + saved.getId()).with(admin()).with(csrf())
                        .param("name", "ops-pd").param("type", "PAGERDUTY").param("pagerdutyRoutingKey", "R0UT1NG"))
                .andExpect(redirectedUrl("/admin/notification-providers"));
        NotificationProvider edited = providers.findById(saved.getId()).orElseThrow();
        assertThat(edited.getType()).isEqualTo(NotificationProviderType.PAGERDUTY);
        assertThat(edited.getPagerdutyRoutingKey()).isEqualTo("R0UT1NG");
        assertThat(edited.getTelegramBotToken()).isNull();
    }

    @Test
    void policyStoresDelayAndQuietHoursAndRejectsBadValues() throws Exception {
        NotificationProvider provider = providers.save(NotificationProvider.builder()
                .name("slack-for-policy").type(NotificationProviderType.SLACK).slackWebhookUrl("https://hooks.example/x").build());

        mvc.perform(post("/admin/notification-policies/new").with(admin()).with(csrf())
                        .param("name", "night shift").param("providerId", provider.getId().toString())
                        .param("notifyOnOutageStarted", "true").param("startDelaySeconds", "120")
                        .param("quietHoursEnabled", "true").param("quietStart", "22:00").param("quietEnd", "07:30"))
                .andExpect(redirectedUrl("/admin/notification-policies"));
        NotificationPolicy saved = policies.findAll().stream()
                .filter(p -> "night shift".equals(p.getName())).findFirst().orElseThrow();
        assertThat(saved.getStartDelaySeconds()).isEqualTo(120);
        assertThat(saved.isQuietHoursEnabled()).isTrue();
        assertThat(saved.getQuietStart()).isEqualTo(LocalTime.of(22, 0));
        assertThat(saved.getQuietEnd()).isEqualTo(LocalTime.of(7, 30));

        mvc.perform(get("/admin/notification-policies/edit/" + saved.getId()).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"startDelaySeconds\"")))
                .andExpect(content().string(containsString("value=\"22:00\"")));

        mvc.perform(post("/admin/notification-policies/new").with(admin()).with(csrf())
                        .param("name", "broken").param("providerId", provider.getId().toString())
                        .param("quietHoursEnabled", "true").param("quietStart", "22:00"))
                .andExpect(redirectedUrl("/admin/notification-policies/new"));
        mvc.perform(post("/admin/notification-policies/new").with(admin()).with(csrf())
                        .param("name", "broken").param("providerId", provider.getId().toString())
                        .param("startDelaySeconds", "-5"))
                .andExpect(redirectedUrl("/admin/notification-policies/new"));
        assertThat(policies.findAll()).noneMatch(p -> "broken".equals(p.getName()));
    }

    @Test
    void resourceThresholdsAreSavedAndValidated() throws Exception {
        MonitoredResource resource = resources.save(MonitoredResource.builder()
                .name("thr").resourceType(ResourceType.TCP).target("localhost:9").active(false).build());

        mvc.perform(get("/admin/resources/edit/" + resource.getId()).with(admin()))
                .andExpect(content().string(containsString("name=\"outageThreshold\"")))
                .andExpect(content().string(containsString("name=\"recoveryThreshold\"")));

        mvc.perform(post("/admin/resources/edit/" + resource.getId()).with(admin()).with(csrf())
                        .param("name", "thr").param("resourceType", "TCP").param("target", "localhost:9")
                        .param("outageThreshold", "1").param("recoveryThreshold", "5"))
                .andExpect(redirectedUrl("/admin/resources"));
        MonitoredResource saved = resources.findById(resource.getId()).orElseThrow();
        assertThat(saved.getOutageThreshold()).isEqualTo(1);
        assertThat(saved.getRecoveryThreshold()).isEqualTo(5);

        mvc.perform(post("/admin/resources/edit/" + resource.getId()).with(admin()).with(csrf())
                        .param("name", "thr").param("resourceType", "TCP").param("target", "localhost:9")
                        .param("outageThreshold", "0"))
                .andExpect(redirectedUrl("/admin/resources/edit/" + resource.getId()));
        assertThat(resources.findById(resource.getId()).orElseThrow().getOutageThreshold()).isEqualTo(1);
    }
}
