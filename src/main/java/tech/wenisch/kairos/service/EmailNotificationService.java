package tech.wenisch.kairos.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationEvent;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceCertificate;

import java.util.Properties;

@Service
@RequiredArgsConstructor
@Slf4j
public class EmailNotificationService {

    /** Upper bound for connecting to, writing to and reading from the SMTP server. */
    static final String SMTP_TIMEOUT_MS = "15000";

    private final ApplicationTimeService applicationTimeService;

    public void sendOutageNotification(NotificationProvider provider, NotificationEvent event,
                                       Outage outage, MonitoredResource resource) {
        String subject = buildSubject(event, resource);
        String body = buildBody(event, outage, resource);
        send(provider, subject, body);
    }

    public void sendTestNotification(NotificationProvider provider) {
        send(provider, "Kairos – Test Notification", "This is a test notification from Kairos. Your email provider is configured correctly.");
    }

    public void sendCertificateExpiryNotification(NotificationProvider provider, MonitoredResource resource,
                                                  ResourceCertificate certificate) {
        boolean expired = certificate.getNotifiedStage() == ResourceCertificate.ExpiryStage.EXPIRED;
        String subject = (expired ? "⚠️ Certificate expired: " : "⚠️ Certificate expires soon: ") + resource.getName();
        String body = "Kairos Notification\n\n"
                + "Event:    " + (expired ? "Certificate Expired" : "Certificate Expiring") + "\n"
                + "Resource: " + resource.getName() + "\n"
                + "Target:   " + resource.getTarget() + "\n"
                + "Host:     " + certificate.getHost() + "\n"
                + "Subject:  " + certificate.getSubject() + "\n"
                + "Issuer:   " + certificate.getIssuer() + "\n"
                + "Expires:  " + applicationTimeService.format(certificate.getNotAfter()) + "\n";
        send(provider, subject, body);
    }

    private void send(NotificationProvider provider, String subject, String body) {
        JavaMailSenderImpl mailSender = buildMailSender(provider);
        try {
            mailSender.send(mimeMessage -> {
                MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, false, "UTF-8");
                helper.setFrom(provider.getSenderEmail());
                helper.setTo(provider.getRecipientEmail());
                helper.setSubject(subject);
                helper.setText(body, false);
            });
            log.info("Email notification sent to {} (subject: {})", provider.getRecipientEmail(), subject);
        } catch (Exception e) {
            log.error("Failed to send email notification via provider '{}': {}", provider.getName(), e.getMessage(), e);
            throw new RuntimeException("Email send failed: " + e.getMessage(), e);
        }
    }

    JavaMailSenderImpl buildMailSender(NotificationProvider provider) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(provider.getSmtpHost());
        sender.setPort(provider.getSmtpPort() != null ? provider.getSmtpPort() : 587);
        if (provider.getSmtpUsername() != null && !provider.getSmtpUsername().isBlank()) {
            sender.setUsername(provider.getSmtpUsername());
            sender.setPassword(provider.getSmtpPassword());
        }

        Properties props = sender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        boolean useTls = Boolean.TRUE.equals(provider.getSmtpUseTls());
        props.put("mail.smtp.auth", provider.getSmtpUsername() != null && !provider.getSmtpUsername().isBlank());
        props.put("mail.smtp.starttls.enable", useTls);
        // JavaMail waits forever by default. A mail server that silently drops packets would otherwise
        // block the thread that reports the outage, together with the database connection it holds.
        for (String protocol : new String[] {"smtp", "smtps"}) {
            props.put("mail." + protocol + ".connectiontimeout", SMTP_TIMEOUT_MS);
            props.put("mail." + protocol + ".timeout", SMTP_TIMEOUT_MS);
            props.put("mail." + protocol + ".writetimeout", SMTP_TIMEOUT_MS);
        }
        return sender;
    }

    private String buildSubject(NotificationEvent event, MonitoredResource resource) {
        return switch (event) {
            case OUTAGE_STARTED -> "⚠️ Outage started: " + resource.getName();
            case OUTAGE_ENDED   -> "✅ Outage resolved: " + resource.getName();
        };
    }

    private String buildBody(NotificationEvent event, Outage outage, MonitoredResource resource) {
        StringBuilder sb = new StringBuilder();
        sb.append("Kairos Notification\n\n");
        sb.append("Event:    ").append(event == NotificationEvent.OUTAGE_STARTED ? "Outage Started" : "Outage Resolved").append("\n");
        sb.append("Resource: ").append(resource.getName()).append("\n");
        sb.append("Type:     ").append(resource.getResourceType()).append("\n");
        sb.append("Target:   ").append(resource.getTarget()).append("\n");
        sb.append("Started:  ").append(outage.getStartDate() != null ? applicationTimeService.format(outage.getStartDate(), "yyyy-MM-dd HH:mm:ss") : "-").append("\n");
        if (event == NotificationEvent.OUTAGE_ENDED && outage.getEndDate() != null) {
            sb.append("Resolved: ").append(applicationTimeService.format(outage.getEndDate(), "yyyy-MM-dd HH:mm:ss")).append("\n");
        }
        return sb.toString();
    }
}
