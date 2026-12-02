package tech.wenisch.kairos.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceCertificate;
import tech.wenisch.kairos.repository.ResourceCertificateRepository;
import tech.wenisch.kairos.entity.ResourceFavicon;
import tech.wenisch.kairos.repository.ResourceFaviconRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.OutageRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ResourceDetailIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MonitoredResourceRepository resourceRepository;

    @Autowired
    private CheckResultRepository checkResultRepository;

    @Autowired
    private OutageRepository outageRepository;

    @Autowired
    private ResourceCertificateRepository certificateRepository;

    @Test
    void detailPageShowsStoredCertificateOnlyForHttpsTargets() throws Exception {
        MonitoredResource resource = resourceRepository.save(MonitoredResource.builder()
                .name("Secured service")
                .resourceType(ResourceType.HTTP)
                .target("https://secured.example.invalid")
                .active(true)
                .createdAt(LocalDateTime.now().minusDays(1))
                .build());
        certificateRepository.save(ResourceCertificate.builder()
                .resource(resource)
                .issuer("CN=Example Issuing CA")
                .subjectAltNames("secured.example.invalid")
                .notBefore(LocalDateTime.now().minusDays(80))
                .notAfter(LocalDateTime.now().plusDays(10))
                .capturedAt(LocalDateTime.now())
                .verified(true)
                .build());

        mockMvc.perform(get("/resources/{id}", resource.getId()).with(user("viewer")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("CN=Example Issuing CA")))
                .andExpect(content().string(containsString("Expires soon")));

        // Anonymous visitors only see it when URLs are always displayed.
        mockMvc.perform(get("/resources/{id}", resource.getId()))
                .andExpect(content().string(not(containsString("CN=Example Issuing CA"))));

        resource.setTarget("http://secured.example.invalid");
        resourceRepository.save(resource);
        mockMvc.perform(get("/resources/{id}", resource.getId()).with(user("viewer")))
                .andExpect(content().string(not(containsString("CN=Example Issuing CA"))));

        // The database cascade removes the certificate with its resource.
        resourceRepository.delete(resource);
        assertThat(certificateRepository.findByResourceId(resource.getId())).isEmpty();
    }

    @Autowired
    private ResourceFaviconRepository faviconRepository;

    @Autowired
    private ResourceTypeConfigRepository configRepository;

    @Test
    void faviconIsShownAndServedAccordingToTheSettings() throws Exception {
        String target = "https://icon.example.invalid";
        MonitoredResource resource = resourceRepository.save(MonitoredResource.builder()
                .name("Service with icon")
                .resourceType(ResourceType.HTTP)
                .target(target)
                .active(true)
                .createdAt(LocalDateTime.now().minusDays(1))
                .build());
        faviconRepository.save(ResourceFavicon.builder()
                .resource(resource)
                .target(target)
                .content(new byte[]{1, 2, 3})
                .contentType("image/png")
                .attemptedAt(LocalDateTime.now())
                .fetchedAt(LocalDateTime.now())
                .build());
        String iconPath = "/resources/" + resource.getId() + "/favicon";
        try {
            mockMvc.perform(get("/resources/{id}", resource.getId()))
                    .andExpect(content().string(containsString(iconPath + "?v=")));
            mockMvc.perform(get("/"))
                    .andExpect(content().string(containsString(iconPath + "?v=")));
            mockMvc.perform(get(iconPath))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType("image/png"))
                    .andExpect(content().bytes(new byte[]{1, 2, 3}))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andExpect(header().string("Content-Security-Policy", containsString("sandbox")));

            configure(true, true);
            mockMvc.perform(get(iconPath)).andExpect(status().isNotFound());
            mockMvc.perform(get(iconPath).with(user("viewer"))).andExpect(status().isOk());
            mockMvc.perform(get("/")).andExpect(content().string(not(containsString(iconPath))));

            configure(false, false);
            mockMvc.perform(get(iconPath).with(user("viewer"))).andExpect(status().isNotFound());
            mockMvc.perform(get("/resources/{id}", resource.getId()).with(user("viewer")))
                    .andExpect(content().string(not(containsString(iconPath))));
        } finally {
            configure(true, false);
            resourceRepository.delete(resource);
        }
        assertThat(faviconRepository.findByResourceId(resource.getId())).isEmpty();
    }

    private void configure(boolean enabled, boolean followUrlVisibility) {
        configRepository.findAll().forEach(config -> {
            config.setFaviconEnabled(enabled);
            config.setFaviconFollowUrlVisibility(followUrlVisibility);
            configRepository.save(config);
        });
    }

    @Test
    void detailPageRendersForAResourceWhoseLatestCheckReturned503() throws Exception {
        MonitoredResource resource = resourceRepository.save(MonitoredResource.builder()
                .name("Unavailable service")
                .resourceType(ResourceType.HTTP)
                .target("https://example.invalid")
                .active(true)
                .createdAt(LocalDateTime.now().minusDays(1))
                .build());
        checkResultRepository.save(CheckResult.builder()
                .resource(resource)
                .status(CheckStatus.NOT_AVAILABLE)
                .errorCode("503")
                .message("HTTP 503 Service Unavailable")
                .checkedAt(LocalDateTime.now())
                .build());
        outageRepository.save(Outage.builder()
                .resource(resource)
                .startDate(LocalDateTime.now().minusMinutes(5))
                .active(true)
                .build());

        mockMvc.perform(get("/resources/{id}", resource.getId()))
                .andExpect(status().isOk())
                .andExpect(view().name("detail"))
                .andExpect(content().string(containsString("Active Outage")))
                .andExpect(content().string(containsString("data-outage-start=")));
    }
}
