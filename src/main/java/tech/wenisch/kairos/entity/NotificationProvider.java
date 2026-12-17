package tech.wenisch.kairos.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NotificationProvider {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 255)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private NotificationProviderType type;

    // Email fields
    private String smtpHost;
    private Integer smtpPort;
    private String smtpUsername;
    private String smtpPassword;

    @Builder.Default
    private Boolean smtpUseTls = true;

    private String senderEmail;
    private String recipientEmail;

    // Webhook fields
    @Column(length = 2048)
    private String webhookUrl;

    @Column(columnDefinition = "TEXT")
    private String webhookBodyTemplate;

    // Discord fields
    @Column(length = 2048)
    private String discordWebhookUrl;

    // Mattermost fields
    @Column(length = 2048)
    private String mattermostWebhookUrl;

    @Column(length = 255)
    private String mattermostChannel;

    @Column(length = 255)
    private String mattermostUsername;

    // Slack / Microsoft Teams fields
    @Column(length = 2048)
    private String slackWebhookUrl;

    /** Power Automate "When a Teams webhook request is received" URL; receives an Adaptive Card. */
    @Column(length = 2048)
    private String teamsWebhookUrl;

    // Telegram fields
    @Column(length = 255)
    private String telegramBotToken;

    @Column(length = 255)
    private String telegramChatId;

    // PagerDuty field (Events API v2 integration key)
    @Column(length = 255)
    private String pagerdutyRoutingKey;

    // Applies to all HTTP-based providers (webhook, Discord, Mattermost, GitLab)
    @Builder.Default
    private Boolean ignoreTls = false;

    // GitLab fields
    @Column(length = 2048)
    private String gitlabBaseUrl;

    @Column(length = 255)
    private String gitlabProjectId;

    @Column(length = 255)
    private String gitlabToken;
}
