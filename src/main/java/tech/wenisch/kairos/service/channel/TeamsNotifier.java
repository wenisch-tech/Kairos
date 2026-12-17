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
import tech.wenisch.kairos.service.NotificationHttpClientFactory;

/**
 * Microsoft Teams through a Power Automate workflow ("When a Teams webhook request is received"),
 * which takes an Adaptive Card. The retired Office 365 connector webhooks are not supported.
 */
@Component
@RequiredArgsConstructor
public class TeamsNotifier implements ChannelNotifier {

    private final NotificationHttpClientFactory httpClientFactory;

    @Override
    public NotificationProviderType type() {
        return NotificationProviderType.TEAMS;
    }

    @Override
    public void send(NotificationProvider provider, NotificationMessage message, MonitoredResource resource) {
        String url = provider.getTeamsWebhookUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("No Teams workflow URL configured");
        }
        ChannelHttp.postJson(httpClientFactory.forProvider(provider, resource), url, payload(message), "Teams");
    }

    static Map<String, Object> payload(NotificationMessage message) {
        List<Map<String, Object>> body = new ArrayList<>();
        Map<String, Object> title = new LinkedHashMap<>();
        title.put("type", "TextBlock");
        title.put("text", message.emoji() + " " + message.title());
        title.put("weight", "Bolder");
        title.put("size", "Medium");
        title.put("wrap", true);
        title.put("color", switch (message.kind()) {
            case PROBLEM -> "Attention";
            case RECOVERY -> "Good";
            case WARNING -> "Warning";
            case INFO -> "Accent";
        });
        body.add(title);

        if (message.text() != null && !message.text().equals(message.title())) {
            body.add(Map.of("type", "TextBlock", "text", message.text(), "wrap", true));
        }
        if (!message.facts().isEmpty()) {
            List<Map<String, String>> facts = message.facts().stream()
                    .map(f -> Map.of("title", f.name(), "value", String.valueOf(f.value())))
                    .toList();
            body.add(Map.of("type", "FactSet", "facts", facts));
        }

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
        card.put("type", "AdaptiveCard");
        card.put("version", "1.4");
        card.put("body", body);
        if (message.link() != null) {
            card.put("actions", List.of(Map.of("type", "Action.OpenUrl", "title", "Open", "url", message.link())));
        }

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("contentType", "application/vnd.microsoft.card.adaptive");
        attachment.put("contentUrl", null);
        attachment.put("content", card);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("type", "message");
        envelope.put("attachments", List.of(attachment));
        return envelope;
    }
}
