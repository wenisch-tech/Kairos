package tech.wenisch.kairos.service.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationEvent;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationProviderType;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.service.ApplicationTimeService;
import tech.wenisch.kairos.service.NotificationHttpClientFactory;

class ChannelNotifierPayloadTest {

    private ApplicationTimeService time;
    private NotificationMessageFactory factory;
    private MonitoredResource resource;
    private Outage outage;

    @BeforeEach
    void setUp() {
        time = mock(ApplicationTimeService.class);
        when(time.format(any(LocalDateTime.class), any(String.class))).thenReturn("2026-12-17 10:00:00");
        when(time.toEpochSeconds(any(LocalDateTime.class))).thenReturn(1_800_000_000L);
        factory = new NotificationMessageFactory(time);
        resource = MonitoredResource.builder().id(7L).name("API <prod>").resourceType(ResourceType.HTTP)
                .target("https://api.example.com").build();
        outage = Outage.builder().id(3L).resource(resource)
                .startDate(LocalDateTime.of(2026, 12, 17, 10, 0)).endDate(LocalDateTime.of(2026, 12, 17, 10, 30)).build();
    }

    private NotificationMessage started() {
        return factory.outage(NotificationEvent.OUTAGE_STARTED, outage, resource);
    }

    private NotificationMessage ended() {
        return factory.outage(NotificationEvent.OUTAGE_ENDED, outage, resource);
    }

    @Test
    void factoryDescribesStartAndRecoveryAndSharesTheDedupKey() {
        assertThat(started().kind()).isEqualTo(NotificationMessage.Kind.PROBLEM);
        assertThat(started().resolve()).isFalse();
        assertThat(ended().kind()).isEqualTo(NotificationMessage.Kind.RECOVERY);
        assertThat(ended().resolve()).isTrue();
        assertThat(ended().dedupKey()).isEqualTo(started().dedupKey()).isEqualTo("kairos-outage-7");
        assertThat(ended().facts()).extracting(NotificationMessage.Fact::name).contains("Resolved", "Duration");
        assertThat(ended().facts()).filteredOn(f -> f.name().equals("Duration")).singleElement()
                .extracting(NotificationMessage.Fact::value).isEqualTo("30m 0s");
    }

    @Test
    void slackSendsAColoredAttachment() {
        Map<String, Object> body = SlackNotifier.payload(started(), time);
        assertThat(body.get("text").toString()).contains("Outage started: API <prod>");
        @SuppressWarnings("unchecked")
        Map<String, Object> attachment = ((List<Map<String, Object>>) body.get("attachments")).get(0);
        assertThat(attachment).containsEntry("color", "#E01E5A").containsEntry("title_link", "https://api.example.com")
                .containsEntry("ts", 1_800_000_000L);
    }

    @Test
    void teamsSendsAnAdaptiveCardWithFactsAndAnOpenAction() {
        Map<String, Object> envelope = TeamsNotifier.payload(ended());
        assertThat(envelope).containsEntry("type", "message");
        @SuppressWarnings("unchecked")
        Map<String, Object> attachment = ((List<Map<String, Object>>) envelope.get("attachments")).get(0);
        assertThat(attachment).containsEntry("contentType", "application/vnd.microsoft.card.adaptive");
        @SuppressWarnings("unchecked")
        Map<String, Object> card = (Map<String, Object>) attachment.get("content");
        assertThat(card).containsEntry("type", "AdaptiveCard").containsKey("actions");
        assertThat(card.get("body").toString()).contains("FactSet", "Good");
    }

    @Test
    void telegramEscapesHtmlAndStaysWithinTheMessageLimit() {
        Map<String, Object> body = TelegramNotifier.payload("-100123", started());
        assertThat(body).containsEntry("chat_id", "-100123").containsEntry("parse_mode", "HTML");
        assertThat(body.get("text").toString()).contains("API &lt;prod&gt;").doesNotContain("<prod>");

        NotificationMessage huge = new NotificationMessage(NotificationMessage.Kind.INFO, "t", "x".repeat(10_000),
                List.of(), null, null, null, false);
        assertThat(TelegramNotifier.payload("1", huge).get("text").toString()).hasSizeLessThanOrEqualTo(4096);
    }

    @Test
    void telegramErrorsNeverContainTheBotToken() {
        NotificationHttpClientFactory clients = mock(NotificationHttpClientFactory.class);
        RestTemplate failing = new RestTemplate() {
            @Override
            public <T> org.springframework.http.ResponseEntity<T> postForEntity(String url, Object request, Class<T> type,
                                                                                 Object... vars) {
                throw new IllegalStateException("POST request for \"" + url + "\" failed");
            }
        };
        when(clients.forProvider(any(), any())).thenReturn(failing);
        NotificationProvider provider = NotificationProvider.builder().type(NotificationProviderType.TELEGRAM)
                .telegramBotToken("123456:SECRET-TOKEN").telegramChatId("1").build();

        assertThatThrownBy(() -> new TelegramNotifier(clients).send(provider, started(), resource))
                .isInstanceOf(RuntimeException.class)
                .hasMessageNotContaining("SECRET-TOKEN")
                .hasMessageContaining("<bot token>");
    }

    @Test
    void pagerDutyTriggersWithSeverityAndResolvesWithTheSameKey() {
        Map<String, Object> trigger = PagerDutyNotifier.payload("KEY", started());
        assertThat(trigger).containsEntry("event_action", "trigger").containsEntry("dedup_key", "kairos-outage-7")
                .containsEntry("routing_key", "KEY").containsKey("payload");
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) trigger.get("payload");
        assertThat(payload).containsEntry("severity", "error").containsEntry("source", "Kairos");

        Map<String, Object> resolve = PagerDutyNotifier.payload("KEY", ended());
        assertThat(resolve).containsEntry("event_action", "resolve").containsEntry("dedup_key", "kairos-outage-7")
                .doesNotContainKey("payload");
    }

    @Test
    void certificateWarningsAreWarningsWithTheirOwnDedupKey() {
        var cert = new tech.wenisch.kairos.entity.ResourceCertificate();
        cert.setNotifiedStage(tech.wenisch.kairos.entity.ResourceCertificate.ExpiryStage.EXPIRED);
        cert.setNotAfter(LocalDateTime.of(2026, 12, 1, 0, 0));
        NotificationMessage message = factory.certificate(resource, cert);
        assertThat(message.kind()).isEqualTo(NotificationMessage.Kind.WARNING);
        assertThat(message.title()).startsWith("Certificate expired");
        assertThat(message.dedupKey()).isEqualTo("kairos-certificate-7");
        assertThat(PagerDutyNotifier.payload("K", message).get("payload").toString()).contains("severity=warning");
    }
}
