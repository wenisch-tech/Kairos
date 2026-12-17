package tech.wenisch.kairos.service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;

/** Push monitoring: the monitored job reports in; a missing report is the failure. */
@Service
@RequiredArgsConstructor
public class HeartbeatService {

    public static final int DEFAULT_INTERVAL_SECONDS = 300;
    public static final int DEFAULT_GRACE_SECONDS = 60;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MonitoredResourceRepository resourceRepository;
    private final CheckResultRepository checkResultRepository;
    private final ResourceStatusStreamService resourceStatusStreamService;
    private final OutageService outageService;
    private final MetricsService metricsService;
    private final ApplicationTimeService applicationTimeService;

    /** 256 bits, URL-safe. */
    public static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Stores the heartbeat. False when no resource has this token. */
    public boolean receive(String token) {
        if (token == null || token.isBlank() || token.length() > 64) {
            return false;
        }
        return resourceRepository.recordHeartbeat(token, applicationTimeService.now()) > 0;
    }

    public CheckResult check(MonitoredResource resource) {
        // The passed entity may predate the latest heartbeat, so read the stored value.
        MonitoredResource current = resourceRepository.findById(resource.getId()).orElse(resource);
        LocalDateTime now = applicationTimeService.now();
        // If the previous check was a maintenance placeholder, maintenance just ended. The job may have been
        // paused with it, so it gets a fresh period before it counts as late.
        LocalDateTime maintenanceEnded = checkResultRepository.findTopByResourceOrderByCheckedAtDesc(resource)
                .filter(r -> MaintenanceWindowService.MAINTENANCE_ERROR_CODE.equals(r.getErrorCode()))
                .map(CheckResult::getCheckedAt)
                .orElse(null);
        Verdict verdict = evaluate(current, now, maintenanceEnded);
        CheckResult saved = checkResultRepository.save(CheckResult.builder()
                .resource(resource)
                .status(verdict.status())
                .checkedAt(now)
                .message(verdict.message())
                .errorCode(verdict.errorCode())
                .build());
        metricsService.recordCheckResult(saved);
        outageService.evaluate(resource);
        resourceStatusStreamService.publishResourceUpdate(resource);
        return saved;
    }

    record Verdict(CheckStatus status, String message, String errorCode) {
    }

    static Verdict evaluate(MonitoredResource resource, LocalDateTime now) {
        return evaluate(resource, now, null);
    }

    /**
     * @param lastMaintenanceCheck time of the last maintenance placeholder, or null. Counts like a heartbeat
     *        for the purpose of the deadline, but does not make the resource available.
     */
    static Verdict evaluate(MonitoredResource resource, LocalDateTime now, LocalDateTime lastMaintenanceCheck) {
        int interval = positiveOr(resource.getHeartbeatIntervalSeconds(), DEFAULT_INTERVAL_SECONDS);
        int grace = positiveOr(resource.getHeartbeatGraceSeconds(), DEFAULT_GRACE_SECONDS);
        Duration allowed = Duration.ofSeconds((long) interval + grace);

        LocalDateTime last = resource.getLastHeartbeatAt();
        // Until the first heartbeat, give the job a full period from creation before complaining.
        LocalDateTime reference = last != null ? last : resource.getCreatedAt();
        boolean afterMaintenance = lastMaintenanceCheck != null
                && (reference == null || lastMaintenanceCheck.isAfter(reference));
        if (afterMaintenance) {
            reference = lastMaintenanceCheck;
        }
        if (reference == null) {
            return new Verdict(CheckStatus.UNKNOWN, "Waiting for the first heartbeat", "NO_HEARTBEAT_YET");
        }
        Duration age = Duration.between(reference, now);
        boolean heard = last != null && !afterMaintenance;
        if (age.compareTo(allowed) <= 0) {
            if (heard) {
                return new Verdict(CheckStatus.AVAILABLE, "Last heartbeat " + age.toSeconds() + " s ago", null);
            }
            return new Verdict(CheckStatus.UNKNOWN, afterMaintenance
                    ? "Waiting for a heartbeat after maintenance" : "Waiting for the first heartbeat", "NO_HEARTBEAT_YET");
        }
        if (afterMaintenance) {
            return new Verdict(CheckStatus.NOT_AVAILABLE, "No heartbeat since maintenance ended (allowed "
                    + allowed.toSeconds() + " s)", "HEARTBEAT_MISSED");
        }
        return new Verdict(CheckStatus.NOT_AVAILABLE, last != null
                ? "No heartbeat for " + age.toSeconds() + " s (allowed " + allowed.toSeconds() + " s)"
                : "No heartbeat received since creation (allowed " + allowed.toSeconds() + " s)",
                "HEARTBEAT_MISSED");
    }

    private static int positiveOr(Integer value, int fallback) {
        return value != null && value > 0 ? value : fallback;
    }
}
