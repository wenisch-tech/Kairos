package tech.wenisch.kairos.service;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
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

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Sends notifications to a Mattermost incoming webhook as message attachments. */
@Service
@RequiredArgsConstructor
@Slf4j
public class MattermostNotificationService {

    private static final String COLOR_RED = "#FF0000";
    private static final String COLOR_GREEN = "#2ECC71";
    private static final String DEFAULT_USERNAME = "Kairos";
    private static final int MAX_GROUP_LINES = 50;
    /** Must be publicly reachable: Mattermost loads it, and the Kairos instance may be internal. */
    private static final String ICON_URL = "https://wenisch.tech/solutions/kairos/docs/img/kairos.png";

    private final ApplicationTimeService applicationTimeService;
    private final NotificationHttpClientFactory httpClientFactory;
    private final ObjectMapper objectMapper;

    /** A message is sent once no further outage event arrived for this long ... */
    @Value("${kairos.notifications.group-wait:30s}")
    private Duration groupWait = Duration.ofSeconds(30);

    /** ... but never later than this after the first event of the group. */
    @Value("${kairos.notifications.group-max-wait:2m}")
    private Duration groupMaxWait = Duration.ofMinutes(2);

    private final Map<Long, Batch> pending = new HashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "mattermost-notifications");
        thread.setDaemon(true);
        return thread;
    });

    private record Item(NotificationEvent event, Outage outage, MonitoredResource resource) {}

    /** The outage events collected for one provider. */
    private static final class Batch {
        private final List<Item> items = new ArrayList<>();
        private final long deadline;
        private NotificationProvider provider;
        private ScheduledFuture<?> timer;

        private Batch(long deadline) {
            this.deadline = deadline;
        }
    }

    /** Queues the event, so that outages happening together end up in one message. */
    public synchronized void sendOutageNotification(NotificationProvider provider, NotificationEvent event,
                                                    Outage outage, MonitoredResource resource) {
        long now = System.nanoTime();
        Batch batch = pending.computeIfAbsent(provider.getId(), id -> new Batch(now + groupMaxWait.toNanos()));
        batch.provider = provider;
        // Several policies may point to the same provider.
        if (batch.items.stream().noneMatch(i -> i.event() == event && i.outage() == outage)) {
            batch.items.add(new Item(event, outage, resource));
        }
        if (batch.timer != null) {
            batch.timer.cancel(false);
        }
        long delay = Math.max(0, Math.min(groupWait.toNanos(), batch.deadline - now));
        batch.timer = scheduler.schedule(() -> flush(provider.getId()), delay, TimeUnit.NANOSECONDS);
    }

    void flush(Long providerId) {
        Batch batch;
        synchronized (this) {
            batch = pending.remove(providerId);
        }
        if (batch == null) {
            return;
        }
        for (NotificationEvent event : NotificationEvent.values()) {
            List<Item> items = batch.items.stream().filter(i -> i.event() == event).toList();
            if (items.isEmpty()) {
                continue;
            }
            // Ignore TLS errors if any of the affected resources asks for it.
            MonitoredResource resource = items.stream().map(Item::resource)
                    .filter(MonitoredResource::isSkipTls).findFirst().orElse(items.get(0).resource());
            try {
                post(batch.provider, resource, items.size() == 1
                        ? buildPayload(batch.provider, event, items.get(0).outage(), resource)
                        : buildGroupPayload(batch.provider, event, items));
            } catch (Exception e) {
                log.error("Failed to send {} Mattermost outage notification(s) via provider '{}': {}",
                        items.size(), batch.provider.getName(), e.getMessage());
            }
        }
    }

    @PreDestroy
    void flushAll() {
        scheduler.shutdown();
        List<Long> providerIds;
        synchronized (this) {
            providerIds = new ArrayList<>(pending.keySet());
        }
        providerIds.forEach(this::flush);
    }

    private Map<String, Object> buildGroupPayload(NotificationProvider provider, NotificationEvent event,
                                                  List<Item> items) {
        boolean started = event == NotificationEvent.OUTAGE_STARTED;
        String headline = (started ? ":warning: " : ":white_check_mark: ") + items.size()
                + (started ? " outages started" : " outages resolved");

        StringBuilder text = new StringBuilder();
        for (Item item : items.stream().limit(MAX_GROUP_LINES).toList()) {
            Outage outage = item.outage();
            text.append("- **").append(item.resource().getName()).append("** ").append(item.resource().getTarget());
            if (started && outage.getStartDate() != null) {
                text.append(" (since ")
                        .append(applicationTimeService.format(outage.getStartDate(), "yyyy-MM-dd HH:mm:ss")).append(')');
            } else if (!started && outage.getStartDate() != null && outage.getEndDate() != null) {
                text.append(" (after ")
                        .append(formatDuration(Duration.between(outage.getStartDate(), outage.getEndDate()))).append(')');
            }
            text.append('\n');
        }
        if (items.size() > MAX_GROUP_LINES) {
            text.append("… and ").append(items.size() - MAX_GROUP_LINES).append(" more");
        }
        String names = items.stream().limit(5).map(i -> i.resource().getName()).collect(Collectors.joining(", "))
                + (items.size() > 5 ? ", …" : "");

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("fallback", headline + " (" + names + ")");
        attachment.put("color", started ? COLOR_RED : COLOR_GREEN);
        attachment.put("author_name", "Kairos");
        attachment.put("title", headline);
        attachment.put("text", text.toString().stripTrailing());
        attachment.put("footer", "Kairos");
        return envelope(provider, "#### " + headline + "\n" + names, attachment);
    }

    public void sendTestNotification(NotificationProvider provider) {
        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("fallback", "Kairos – Test Notification");
        attachment.put("color", COLOR_GREEN);
        attachment.put("author_name", "Kairos");
        attachment.put("title", "Kairos – Test Notification");
        attachment.put("text", "Your Mattermost provider is configured correctly. :tada:");
        attachment.put("footer", "Kairos");
        post(provider, null, envelope(provider, "#### :white_check_mark: Kairos test notification", attachment));
    }

    public void sendCertificateExpiryNotification(NotificationProvider provider, MonitoredResource resource,
                                                  ResourceCertificate certificate) {
        boolean expired = certificate.getNotifiedStage() == ResourceCertificate.ExpiryStage.EXPIRED;
        String headline = (expired ? ":warning: Certificate expired" : ":warning: Certificate expires soon")
                + ": " + resource.getName();

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("fallback", headline + " (" + resource.getTarget() + ")");
        attachment.put("color", COLOR_RED);
        attachment.put("author_name", "Kairos");
        attachment.put("title", headline);
        attachment.put("title_link", resource.getTarget());
        attachment.put("fields", List.of(
                field("Resource", resource.getName(), true),
                field("Expires", applicationTimeService.format(certificate.getNotAfter()), true),
                field("Target", resource.getTarget(), false),
                field("Issuer", certificate.getIssuer(), false)));
        attachment.put("footer", "Kairos");
        post(provider, resource, envelope(provider, "#### " + headline + "\n" + resource.getTarget(), attachment));
    }

    private void post(NotificationProvider provider, MonitoredResource resource, Map<String, Object> payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            HttpEntity<String> request = new HttpEntity<>(objectMapper.writeValueAsString(payload), headers);
            httpClientFactory.forProvider(provider, resource)
                    .postForEntity(provider.getMattermostWebhookUrl(), request, String.class);
            log.info("Mattermost notification sent via provider '{}'", provider.getName());
        } catch (Exception e) {
            log.error("Failed to send Mattermost notification via provider '{}': {}", provider.getName(), e.getMessage(), e);
            throw new RuntimeException("Mattermost send failed: " + e.getMessage(), e);
        }
    }

    Map<String, Object> buildPayload(NotificationProvider provider, NotificationEvent event,
                                     Outage outage, MonitoredResource resource) {
        boolean started = event == NotificationEvent.OUTAGE_STARTED;
        String name = resource.getName() != null ? resource.getName() : "-";
        String target = resource.getTarget() != null ? resource.getTarget() : "-";
        String headline = (started ? ":warning: Outage started" : ":white_check_mark: Outage resolved") + ": " + name;

        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(field("Resource", name, true));
        fields.add(field("Type", resource.getResourceType() != null ? resource.getResourceType().name() : "-", true));
        fields.add(field("Target", target, false));
        fields.add(field("Started", outage.getStartDate() != null
                ? applicationTimeService.format(outage.getStartDate(), "yyyy-MM-dd HH:mm:ss") : "-", true));
        if (!started && outage.getEndDate() != null) {
            fields.add(field("Resolved", applicationTimeService.format(outage.getEndDate(), "yyyy-MM-dd HH:mm:ss"), true));
            if (outage.getStartDate() != null) {
                fields.add(field("Duration", formatDuration(Duration.between(outage.getStartDate(), outage.getEndDate())), true));
            }
        }

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("fallback", headline + " (" + target + ")");
        attachment.put("color", started ? COLOR_RED : COLOR_GREEN);
        attachment.put("author_name", "Kairos");
        attachment.put("title", headline);
        if (target.regionMatches(true, 0, "http://", 0, 7) || target.regionMatches(true, 0, "https://", 0, 8)) {
            attachment.put("title_link", target);
        }
        attachment.put("text", started
                ? "**" + name + "** is not available. Kairos will notify you once it recovers."
                : "**" + name + "** is available again.");
        attachment.put("fields", fields);
        attachment.put("footer", "Kairos");
        LocalDateTime when = started ? outage.getStartDate() : (outage.getEndDate() != null ? outage.getEndDate() : outage.getStartDate());
        if (when != null) {
            attachment.put("ts", applicationTimeService.toEpochSeconds(when));
        }
        return envelope(provider, "#### " + headline + "\n" + target, attachment);
    }

    private static String formatDuration(Duration d) {
        long h = d.toHours();
        long m = d.toMinutesPart();
        long s = d.toSecondsPart();
        if (h > 0) return h + "h " + m + "m";
        if (m > 0) return m + "m " + s + "s";
        return s + "s";
    }

    private Map<String, Object> envelope(NotificationProvider provider, String text, Map<String, Object> attachment) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", text);
        if (provider.getMattermostChannel() != null && !provider.getMattermostChannel().isBlank()) {
            body.put("channel", provider.getMattermostChannel().trim());
        }
        String username = provider.getMattermostUsername();
        body.put("username", username != null && !username.isBlank() ? username.trim() : DEFAULT_USERNAME);
        body.put("icon_url", ICON_URL);
        body.put("attachments", List.of(attachment));
        return body;
    }

    private Map<String, Object> field(String title, String value, boolean isShort) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("short", isShort);
        f.put("title", title);
        f.put("value", value);
        return f;
    }
}
