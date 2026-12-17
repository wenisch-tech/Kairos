package tech.wenisch.kairos.service.channel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationProviderType;
import tech.wenisch.kairos.service.ApplicationTimeService;
import tech.wenisch.kairos.service.NotificationHttpClientFactory;

/** Slack incoming webhook. The message is one colored attachment. */
@Component
@RequiredArgsConstructor
public class SlackNotifier implements ChannelNotifier {

    private final NotificationHttpClientFactory httpClientFactory;
    private final ApplicationTimeService applicationTimeService;

    @Override
    public NotificationProviderType type() {
        return NotificationProviderType.SLACK;
    }

    @Override
    public void send(NotificationProvider provider, NotificationMessage message, MonitoredResource resource) {
        String url = provider.getSlackWebhookUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("No Slack webhook URL configured");
        }
        ChannelHttp.postJson(httpClientFactory.forProvider(provider, resource), url, payload(message, applicationTimeService), "Slack");
    }

    static Map<String, Object> payload(NotificationMessage message, ApplicationTimeService time) {
        List<Map<String, Object>> fields = new ArrayList<>();
        for (NotificationMessage.Fact fact : message.facts()) {
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("title", fact.name());
            field.put("value", fact.value());
            field.put("short", fact.value() != null && fact.value().length() < 40);
            fields.add(field);
        }
        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("fallback", message.title());
        attachment.put("color", message.hexColor());
        attachment.put("title", message.title());
        if (message.link() != null) {
            attachment.put("title_link", message.link());
        }
        attachment.put("text", message.text());
        if (!fields.isEmpty()) {
            attachment.put("fields", fields);
        }
        attachment.put("footer", "Kairos");
        if (message.when() != null) {
            attachment.put("ts", time.toEpochSeconds(message.when()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", message.emoji() + " " + message.title());
        body.put("attachments", List.of(attachment));
        return body;
    }
}
