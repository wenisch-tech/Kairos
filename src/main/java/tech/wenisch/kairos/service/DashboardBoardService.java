package tech.wenisch.kairos.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.repository.OutageRepository;

/**
 * Per-resource facts for the Ledger and Group-log landing views: current state in words, how long it has lasted,
 * 30-day availability derived from the recorded outages, and the recent outages themselves.
 */
@Service
@RequiredArgsConstructor
public class DashboardBoardService {

    private static final int WINDOW_DAYS = 90;
    private static final int OUTAGES_PER_RESOURCE = 3;
    private static final int EVENTS_PER_GROUP = 20;
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    private final OutageRepository outageRepository;
    private final ResourceService resourceService;
    private final ApplicationTimeService applicationTimeService;
    private final AvailabilityFormattingService availabilityFormattingService;

    /** One outage as shown in a chip or a timeline row. */
    public record OutageItem(Long resourceId, String resourceName, String when, String duration, boolean ongoing,
                      long endAgeSeconds) {
    }

    /** What a resource row needs beyond the live status stream. */
    public record Facts(
            String state,
            String headline,
            String detail,
            String errorCode,
            String uptime30,
            int outageCount30,
            List<OutageItem> outages) {
    }

    public record Board(Map<Long, Facts> facts, Map<String, List<OutageItem>> eventsByGroup) {
    }

    @Transactional(readOnly = true)
    public Board build(List<MonitoredResource> resources, Map<String, List<MonitoredResource>> resourcesByGroupKey, int decimals) {
        LocalDateTime now = applicationTimeService.now();
        LocalDateTime windowStart = now.minusDays(WINDOW_DAYS);
        Set<Long> ids = resources.stream().map(MonitoredResource::getId).collect(Collectors.toSet());

        Map<Long, List<Outage>> outagesByResource = new HashMap<>();
        for (Outage outage : outageRepository.findAllWithResourceOrderByStartDateDesc()) {
            if (outage.getResource() == null || !ids.contains(outage.getResource().getId())) {
                continue;
            }
            LocalDateTime end = outage.getEndDate() != null ? outage.getEndDate() : now;
            if (end.isBefore(windowStart)) {
                continue;
            }
            outagesByResource.computeIfAbsent(outage.getResource().getId(), key -> new ArrayList<>()).add(outage);
        }

        Map<Long, Facts> facts = new LinkedHashMap<>();
        Map<Long, List<OutageItem>> allItems = new HashMap<>();
        for (MonitoredResource resource : resources) {
            List<Outage> outages = outagesByResource.getOrDefault(resource.getId(), List.of());
            CheckResult latest = resourceService.getLatestCheckResult(resource).orElse(null);
            List<OutageItem> items = outages.stream().map(o -> toItem(resource, o, now)).toList();
            allItems.put(resource.getId(), items);
            facts.put(resource.getId(), factsFor(resource, latest, outages, items, now, windowStart, decimals));
        }

        Map<String, List<OutageItem>> events = new LinkedHashMap<>();
        resourcesByGroupKey.forEach((key, members) -> {
            List<Outage> merged = new ArrayList<>();
            Map<Long, MonitoredResource> byId = new HashMap<>();
            for (MonitoredResource member : members) {
                byId.put(member.getId(), member);
                merged.addAll(outagesByResource.getOrDefault(member.getId(), List.of()));
            }
            merged.sort(Comparator.comparing(Outage::getStartDate).reversed());
            events.put(key, merged.stream()
                    .limit(EVENTS_PER_GROUP)
                    .map(o -> toItem(byId.get(o.getResource().getId()), o, now))
                    .toList());
        });
        return new Board(facts, events);
    }

    private Facts factsFor(MonitoredResource resource, CheckResult latest, List<Outage> outages, List<OutageItem> items,
                           LocalDateTime now, LocalDateTime windowStart, int decimals) {
        String state = latest == null ? "unknown" : switch (latest.getStatus()) {
            case AVAILABLE -> "available";
            case NOT_AVAILABLE -> "not-available";
            default -> "unknown";
        };
        Outage active = outages.stream().filter(Outage::isActive).findFirst().orElse(null);

        String headline;
        String detail;
        if ("not-available".equals(state)) {
            LocalDateTime since = active != null ? active.getStartDate() : latest.getCheckedAt();
            headline = "Down for " + duration(since, now);
            detail = "Since " + stamp(since, now);
        } else if ("available".equals(state)) {
            LocalDateTime lastEnd = outages.stream().map(Outage::getEndDate).filter(Objects::nonNull)
                    .max(LocalDateTime::compareTo).orElse(null);
            LocalDateTime healthySince = lastEnd != null ? lastEnd : resource.getCreatedAt();
            headline = healthySince == null ? "Up" : "Up for " + friendly(healthySince, now);
            detail = "No failed check since then";
        } else {
            headline = "No data yet";
            detail = "Waiting for the first check result";
        }

        String uptime30 = null;
        if (latest != null) {
            LocalDateTime from = resource.getCreatedAt() != null && resource.getCreatedAt().isAfter(windowStart)
                    ? resource.getCreatedAt() : windowStart;
            double windowMinutes = Math.max(1, Duration.between(from, now).toMinutes());
            double downMinutes = 0;
            for (Outage outage : outages) {
                LocalDateTime start = outage.getStartDate().isBefore(from) ? from : outage.getStartDate();
                LocalDateTime end = outage.getEndDate() != null ? outage.getEndDate() : now;
                if (end.isAfter(start)) {
                    downMinutes += Duration.between(start, end).toMinutes();
                }
            }
            double pct = Math.max(0, Math.min(100, 100.0 * (1.0 - downMinutes / windowMinutes)));
            uptime30 = availabilityFormattingService.formatPercentage(pct, decimals);
        }

        String code = "not-available".equals(state) && latest != null && latest.getErrorCode() != null
                && !latest.getErrorCode().isBlank() ? latest.getErrorCode() : null;
        return new Facts(state, headline, detail, code, uptime30, outages.size(),
                items.stream().limit(OUTAGES_PER_RESOURCE).toList());
    }

    private OutageItem toItem(MonitoredResource resource, Outage outage, LocalDateTime now) {
        boolean ongoing = outage.getEndDate() == null;
        LocalDateTime end = ongoing ? now : outage.getEndDate();
        return new OutageItem(resource.getId(), resource.getName(), stamp(outage.getStartDate(), now),
                ongoing ? "ongoing, " + duration(outage.getStartDate(), end) : duration(outage.getStartDate(), end), ongoing,
                // how long ago the outage ended (0 while ongoing); the page filters by the selected range
                ongoing ? 0 : Math.max(0, java.time.Duration.between(end, now).getSeconds()));
    }

    private String stamp(LocalDateTime time, LocalDateTime now) {
        return time.toLocalDate().equals(now.toLocalDate()) ? "Today " + TIME.format(time) : DAY_TIME.format(time);
    }

    /** 2h 18m, 47 min, 3d 4h. */
    static String duration(LocalDateTime start, LocalDateTime end) {
        long minutes = Math.max(0, Duration.between(start, end).toMinutes());
        long days = minutes / 1440;
        long hours = (minutes % 1440) / 60;
        long mins = minutes % 60;
        if (days > 0) {
            return days + "d " + hours + "h";
        }
        if (hours > 0) {
            return hours + "h " + mins + "m";
        }
        return Math.max(mins, 1) + " min";
    }

    /** 4 days, 7 hours, 12 minutes: one unit, for "Up for ...". */
    static String friendly(LocalDateTime start, LocalDateTime end) {
        long minutes = Math.max(0, Duration.between(start, end).toMinutes());
        if (minutes >= 2 * 1440) {
            return minutes / 1440 + " days";
        }
        if (minutes >= 1440) {
            return "1 day";
        }
        if (minutes >= 120) {
            return minutes / 60 + " hours";
        }
        if (minutes >= 60) {
            return "1 hour";
        }
        return Math.max(minutes, 1) + " min";
    }
}
