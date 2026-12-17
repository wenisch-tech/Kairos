package tech.wenisch.kairos.service.channel;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationEvent;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceCertificate;
import tech.wenisch.kairos.service.ApplicationTimeService;
import tech.wenisch.kairos.service.channel.NotificationMessage.Fact;
import tech.wenisch.kairos.service.channel.NotificationMessage.Kind;

@Component
@RequiredArgsConstructor
public class NotificationMessageFactory {

    private static final String TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    private final ApplicationTimeService applicationTimeService;

    public NotificationMessage outage(NotificationEvent event, Outage outage, MonitoredResource resource) {
        boolean started = event == NotificationEvent.OUTAGE_STARTED;
        String name = resource.getName() != null ? resource.getName() : "-";
        String target = resource.getTarget() != null ? resource.getTarget() : "-";

        List<Fact> facts = new ArrayList<>();
        facts.add(new Fact("Resource", name));
        facts.add(new Fact("Type", resource.getResourceType() != null ? resource.getResourceType().name() : "-"));
        facts.add(new Fact("Target", target));
        if (outage.getStartDate() != null) {
            facts.add(new Fact("Started", applicationTimeService.format(outage.getStartDate(), TIME_PATTERN)));
        }
        if (!started && outage.getEndDate() != null) {
            facts.add(new Fact("Resolved", applicationTimeService.format(outage.getEndDate(), TIME_PATTERN)));
            if (outage.getStartDate() != null) {
                facts.add(new Fact("Duration", formatDuration(Duration.between(outage.getStartDate(), outage.getEndDate()))));
            }
        }
        return new NotificationMessage(
                started ? Kind.PROBLEM : Kind.RECOVERY,
                (started ? "Outage started: " : "Outage resolved: ") + name,
                started ? name + " is not available." : name + " is available again.",
                facts,
                target.regionMatches(true, 0, "http://", 0, 7) || target.regionMatches(true, 0, "https://", 0, 8) ? target : null,
                started ? outage.getStartDate() : (outage.getEndDate() != null ? outage.getEndDate() : outage.getStartDate()),
                // One incident per resource, so the recovery closes what the outage opened.
                "kairos-outage-" + resource.getId(),
                !started);
    }

    public NotificationMessage certificate(MonitoredResource resource, ResourceCertificate certificate) {
        boolean expired = certificate.getNotifiedStage() == ResourceCertificate.ExpiryStage.EXPIRED;
        List<Fact> facts = new ArrayList<>();
        facts.add(new Fact("Resource", resource.getName()));
        facts.add(new Fact("Target", resource.getTarget()));
        if (certificate.getNotAfter() != null) {
            facts.add(new Fact("Expires", applicationTimeService.format(certificate.getNotAfter(), TIME_PATTERN)));
        }
        if (certificate.getIssuer() != null) {
            facts.add(new Fact("Issuer", certificate.getIssuer()));
        }
        String title = (expired ? "Certificate expired: " : "Certificate expires soon: ") + resource.getName();
        return new NotificationMessage(Kind.WARNING, title, title, facts, resource.getTarget(),
                certificate.getNotAfter(), "kairos-certificate-" + resource.getId(), false);
    }

    public NotificationMessage test() {
        return new NotificationMessage(Kind.INFO, "Kairos test notification",
                "Your notification provider is configured correctly.", List.of(), null, null, null, false);
    }

    static String formatDuration(Duration d) {
        long h = d.toHours();
        long m = d.toMinutesPart();
        long s = d.toSecondsPart();
        if (h > 0) return h + "h " + m + "m";
        if (m > 0) return m + "m " + s + "s";
        return s + "s";
    }
}
