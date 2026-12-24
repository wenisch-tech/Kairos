package tech.wenisch.kairos.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import tech.wenisch.kairos.entity.NotificationProvider;

class EmailNotificationServiceTest {

    @Test
    void mailSenderNeverWaitsForeverOnTheSmtpServer() {
        EmailNotificationService service = new EmailNotificationService(null);
        NotificationProvider provider = new NotificationProvider();
        provider.setSmtpHost("smtp.example.invalid");
        provider.setSmtpPort(25);

        JavaMailSenderImpl sender = service.buildMailSender(provider);

        // A black-holed mail server must not pin the thread (and the DB connection it holds) for ever.
        for (String protocol : new String[] {"smtp", "smtps"}) {
            assertThat(sender.getJavaMailProperties())
                    .containsEntry("mail." + protocol + ".connectiontimeout", EmailNotificationService.SMTP_TIMEOUT_MS)
                    .containsEntry("mail." + protocol + ".timeout", EmailNotificationService.SMTP_TIMEOUT_MS)
                    .containsEntry("mail." + protocol + ".writetimeout", EmailNotificationService.SMTP_TIMEOUT_MS);
        }
    }
}
