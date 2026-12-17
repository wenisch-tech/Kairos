package tech.wenisch.kairos.service.channel;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Channel independent content of a notification. Each {@link ChannelNotifier} renders it in the
 * format of its service.
 *
 * @param kind     drives color and icon
 * @param link     page the title points to, or null
 * @param dedupKey groups trigger and resolve of one incident (PagerDuty); null for one-off messages
 * @param resolve  true when this message closes the incident identified by {@code dedupKey}
 */
public record NotificationMessage(
        Kind kind,
        String title,
        String text,
        List<Fact> facts,
        String link,
        LocalDateTime when,
        String dedupKey,
        boolean resolve) {

    public enum Kind { PROBLEM, RECOVERY, WARNING, INFO }

    public record Fact(String name, String value) {
    }

    public String hexColor() {
        return switch (kind) {
            case PROBLEM -> "#E01E5A";
            case RECOVERY -> "#2EB67D";
            case WARNING -> "#ECB22E";
            case INFO -> "#1264A3";
        };
    }

    public String emoji() {
        return switch (kind) {
            case PROBLEM -> "🔴";
            case RECOVERY -> "✅";
            case WARNING -> "⚠️";
            case INFO -> "ℹ️";
        };
    }
}
