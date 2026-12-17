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

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import tech.wenisch.kairos.entity.MaintenanceWindow;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.MaintenanceWindowRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MaintenanceAdminIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private MaintenanceWindowRepository windows;
    @Autowired private MonitoredResourceRepository resources;

    @Test
    void createListEditAndDeleteAWindow() throws Exception {
        mvc.perform(post("/admin/maintenance/new").with(user("a@example.com").roles("ADMIN")).with(csrf())
                        .param("name", "Kernel patching")
                        .param("startAt", "2030-01-01T02:00").param("endAt", "2030-01-01T03:00")
                        .param("recurrence", "WEEKLY").param("active", "true").param("scopeType", "ALL"))
                .andExpect(redirectedUrl("/admin/maintenance"));

        MaintenanceWindow saved = windows.findAll().stream()
                .filter(w -> "Kernel patching".equals(w.getName())).findFirst().orElseThrow();
        assertThat(saved.getStartAt()).isNotNull();

        mvc.perform(get("/admin/maintenance").with(user("a@example.com").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Kernel patching")))
                .andExpect(content().string(containsString("Scheduled")));
        mvc.perform(get("/admin/maintenance/edit/" + saved.getId()).with(user("a@example.com").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Kernel patching")));

        mvc.perform(post("/admin/maintenance/delete/" + saved.getId()).with(user("a@example.com").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/admin/maintenance"));
        assertThat(windows.findById(saved.getId())).isEmpty();
    }

    @Test
    void rejectsAWindowThatEndsBeforeItStarts() throws Exception {
        mvc.perform(post("/admin/maintenance/new").with(user("a@example.com").roles("ADMIN")).with(csrf())
                        .param("name", "Backwards")
                        .param("startAt", "2030-01-01T03:00").param("endAt", "2030-01-01T02:00"))
                .andExpect(redirectedUrl("/admin/maintenance/new"));
        assertThat(windows.findAll()).noneMatch(w -> "Backwards".equals(w.getName()));
    }

    @Test
    void resourceEditFormShowsHttpAndTimingOptionsAndSavesThem() throws Exception {
        MonitoredResource resource = resources.save(MonitoredResource.builder()
                .name("web").resourceType(ResourceType.HTTP).target("http://localhost:9/").active(false).build());

        mvc.perform(get("/admin/resources/edit/" + resource.getId()).with(user("a@example.com").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"expectedStatusCodes\"")))
                .andExpect(content().string(containsString("name=\"checkIntervalSeconds\"")));

        mvc.perform(post("/admin/resources/edit/" + resource.getId()).with(user("a@example.com").roles("ADMIN")).with(csrf())
                        .param("name", "web").param("resourceType", "HTTP").param("target", "http://localhost:9/")
                        .param("httpMethod", "POST").param("expectedStatusCodes", "200,404")
                        .param("bodyKeyword", "ok").param("checkIntervalSeconds", "60").param("timeoutSeconds", "5"))
                .andExpect(redirectedUrl("/admin/resources"));

        MonitoredResource reloaded = resources.findById(resource.getId()).orElseThrow();
        assertThat(reloaded.getHttpMethod()).isEqualTo("POST");
        assertThat(reloaded.getExpectedStatusCodes()).isEqualTo("200,404");
        assertThat(reloaded.getBodyKeyword()).isEqualTo("ok");
        assertThat(reloaded.getCheckIntervalSeconds()).isEqualTo(60);
        assertThat(reloaded.getTimeoutSeconds()).isEqualTo(5);
        assertThat(reloaded.isFollowRedirects()).isFalse(); // unchecked checkbox is not submitted
    }
}
