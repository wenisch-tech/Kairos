package tech.wenisch.kairos.service.channel;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationProviderType;
import tech.wenisch.kairos.service.NotificationHttpClientFactory;

/**
 * PagerDuty Events API v2. An outage triggers an incident and the recovery resolves it, tied
 * together by the dedup key (one per resource).
 */
@Component
@RequiredArgsConstructor
public class PagerDutyNotifier implements ChannelNotifier {

    private static final String ENDPOINT = "https://events.pagerduty.com/v2/enqueue";

    private final NotificationHttpClientFactory httpClientFactory;

    @Override
    public NotificationProviderType type() {
        return NotificationProviderType.PAGERDUTY;
    }

    @Override
    public void send(NotificationProvider provider, NotificationMessage message, MonitoredResource resource) {
        String key = provider.getPagerdutyRoutingKey();
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("No PagerDuty integration key configured");
        }
        var client = httpClientFactory.forProvider(provider, resource);
        if (message.dedupKey() == null) {
            // A test message must not leave an open incident behind: trigger it and resolve it right away.
            String testKey = "kairos-test-" + System.currentTimeMillis();
            NotificationMessage trigger = new NotificationMessage(message.kind(), message.title(), message.text(),
                    message.facts(), message.link(), message.when(), testKey, false);
            ChannelHttp.postJson(client, ENDPOINT, payload(key.trim(), trigger), "PagerDuty");
            ChannelHttp.postJson(client, ENDPOINT, payload(key.trim(), new NotificationMessage(message.kind(),
                    message.title(), message.text(), message.facts(), null, message.when(), testKey, true)), "PagerDuty");
            return;
        }
        ChannelHttp.postJson(client, ENDPOINT, payload(key.trim(), message), "PagerDuty");
    }

    static Map<String, Object> payload(String routingKey, NotificationMessage message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("routing_key", routingKey);
        body.put("dedup_key", message.dedupKey());
        body.put("event_action", message.resolve() ? "resolve" : "trigger");
        if (!message.resolve()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("summary", truncate(message.title() + (message.text() != null && !message.text().equals(message.title())
                    ? " - " + message.text() : ""), 1024));
            payload.put("source", "Kairos");
            payload.put("severity", switch (message.kind()) {
                case PROBLEM -> "error";
                case WARNING -> "warning";
                default -> "info";
            });
            Map<String, String> details = new LinkedHashMap<>();
            message.facts().forEach(f -> details.put(f.name(), String.valueOf(f.value())));
            payload.put("custom_details", details);
            body.put("payload", payload);
            if (message.link() != null) {
                body.put("links", java.util.List.of(Map.of("href", message.link(), "text", "Open resource")));
            }
        }
        return body;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
