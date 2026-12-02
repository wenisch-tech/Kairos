package tech.wenisch.kairos.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationEvent;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceCertificate;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class WebhookNotificationService {

    private final ApplicationTimeService applicationTimeService;
    private final NotificationHttpClientFactory httpClientFactory;
    private final ObjectMapper objectMapper;

    public void sendOutageNotification(NotificationProvider provider, NotificationEvent event,
                                       Outage outage, MonitoredResource resource) {
        String body = buildBody(provider.getWebhookBodyTemplate(), event, outage, resource);
        post(provider, resource, body);
    }

    public void sendTestNotification(NotificationProvider provider) {
        String testBody = "{ \"event\": \"TEST\", \"message\": \"Kairos webhook test notification\" }";
        post(provider, null, testBody);
    }

    public void sendCertificateExpiryNotification(NotificationProvider provider, MonitoredResource resource,
                                                  ResourceCertificate certificate) {
        post(provider, resource, buildCertificateBody(provider.getWebhookBodyTemplate(), resource, certificate));
    }

    String buildCertificateBody(String template, MonitoredResource resource, ResourceCertificate certificate) {
        String event = certificate.getNotifiedStage() == ResourceCertificate.ExpiryStage.EXPIRED
                ? "CERTIFICATE_EXPIRED" : "CERTIFICATE_EXPIRING";
        String type = resource.getResourceType() != null ? resource.getResourceType().name() : "";
        String name = resource.getName() != null ? resource.getName() : "";
        String target = resource.getTarget() != null ? resource.getTarget() : "";
        String expires = applicationTimeService.formatIsoUtc(certificate.getNotAfter());
        String issuer = certificate.getIssuer() != null ? certificate.getIssuer() : "";
        if (template == null || template.isBlank()) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("event", event);
            body.put("resource", name);
            body.put("type", type);
            body.put("target", target);
            body.put("certificate_expires", expires);
            body.put("certificate_issuer", issuer);
            return objectMapper.writeValueAsString(body);
        }
        return template
                .replace("{{event_type}}", event)
                .replace("{{resource_name}}", name)
                .replace("{{resource_type}}", type)
                .replace("{{resource_target}}", target)
                .replace("{{outage_start}}", "")
                .replace("{{outage_end}}", "")
                .replace("{{certificate_expires}}", expires)
                .replace("{{certificate_issuer}}", escapeJson(issuer));
    }

    private String escapeJson(String value) {
        String quoted = objectMapper.writeValueAsString(value);
        return quoted.substring(1, quoted.length() - 1);
    }

    private void post(NotificationProvider provider, MonitoredResource resource, String body) {
        String url = provider.getWebhookUrl();
        String providerName = provider.getName();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<String> request = new HttpEntity<>(body, headers);
        try {
            httpClientFactory.forProvider(provider, resource).postForEntity(url, request, String.class);
            log.info("Webhook notification sent to {} via provider '{}'", url, providerName);
        } catch (Exception e) {
            log.error("Failed to send webhook notification via provider '{}': {}", providerName, e.getMessage(), e);
            throw new RuntimeException("Webhook send failed: " + e.getMessage(), e);
        }
    }

    private String buildBody(String template, NotificationEvent event, Outage outage, MonitoredResource resource) {
        if (template == null || template.isBlank()) {
            return buildDefaultBody(event, outage, resource);
        }
        String result = template
                .replace("{{event_type}}", event.name())
                .replace("{{resource_name}}", resource.getName() != null ? resource.getName() : "")
                .replace("{{resource_type}}", resource.getResourceType() != null ? resource.getResourceType().name() : "")
                .replace("{{resource_target}}", resource.getTarget() != null ? resource.getTarget() : "")
                .replace("{{outage_start}}", outage.getStartDate() != null ? applicationTimeService.formatIsoUtc(outage.getStartDate()) : "")
                .replace("{{outage_end}}", outage.getEndDate() != null ? applicationTimeService.formatIsoUtc(outage.getEndDate()) : "");
        return result;
    }

    private String buildDefaultBody(NotificationEvent event, Outage outage, MonitoredResource resource) {
        return String.format(
                "{\"event\":\"%s\",\"resource\":\"%s\",\"type\":\"%s\",\"target\":\"%s\",\"outage_start\":\"%s\",\"outage_end\":\"%s\"}",
                event.name(),
                resource.getName() != null ? resource.getName() : "",
                resource.getResourceType() != null ? resource.getResourceType().name() : "",
                resource.getTarget() != null ? resource.getTarget() : "",
                outage.getStartDate() != null ? applicationTimeService.formatIsoUtc(outage.getStartDate()) : "",
                outage.getEndDate() != null ? applicationTimeService.formatIsoUtc(outage.getEndDate()) : ""
        );
    }
}
