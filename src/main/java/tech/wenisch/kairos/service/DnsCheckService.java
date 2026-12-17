package tech.wenisch.kairos.service;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.dto.InstantCheckExecutionResult;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.repository.CheckResultRepository;

/**
 * Name resolution through the system resolver (A and AAAA records), optionally compared with
 * expected addresses. Other record types would need a DNS client library and are not supported.
 * Answers may be cached by the JVM for a short time (networkaddress.cache.ttl).
 */
@Service
@RequiredArgsConstructor
public class DnsCheckService {

    static final int DEFAULT_TIMEOUT_MS = 5_000;

    private final CheckResultRepository checkResultRepository;
    private final ResourceStatusStreamService resourceStatusStreamService;
    private final OutageService outageService;
    private final MetricsService metricsService;
    private final ApplicationTimeService applicationTimeService;

    public InstantCheckExecutionResult probe(String target) {
        return probe(target, "ANY", null, DEFAULT_TIMEOUT_MS);
    }

    InstantCheckExecutionResult probe(String target, String recordType, String expected, int timeoutMs) {
        long started = System.nanoTime();
        String host = target == null ? "" : target.trim();
        if (host.isEmpty()) {
            return result(CheckStatus.NOT_AVAILABLE, "No host name configured", "INVALID_TARGET", started);
        }
        String type = normalizeType(recordType);
        try {
            InetAddress[] all = BoundedCall.run(() -> InetAddress.getAllByName(host), timeoutMs);
            List<String> resolved = new ArrayList<>();
            for (InetAddress address : all) {
                boolean v4 = address instanceof Inet4Address;
                boolean v6 = address instanceof Inet6Address;
                if ("ANY".equals(type) || ("A".equals(type) && v4) || ("AAAA".equals(type) && v6)) {
                    resolved.add(address.getHostAddress().toLowerCase(Locale.ROOT));
                }
            }
            if (resolved.isEmpty()) {
                return result(CheckStatus.NOT_AVAILABLE, "No " + type + " record for " + host, "NO_RECORD", started);
            }
            List<String> missing = missingExpected(expected, resolved);
            if (!missing.isEmpty()) {
                return result(CheckStatus.NOT_AVAILABLE, host + " resolves to " + String.join(", ", resolved)
                        + " but is missing " + String.join(", ", missing), "UNEXPECTED_ANSWER", started);
            }
            return result(CheckStatus.AVAILABLE, host + " resolves to " + String.join(", ", resolved), null, started);
        } catch (UnknownHostException ex) {
            return result(CheckStatus.NOT_AVAILABLE, "Unknown host: " + host, "DNS_ERROR", started);
        } catch (Exception ex) {
            return result(CheckFailureClassifier.resolveStatus(ex),
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), "CONNECTION_ERROR", started);
        }
    }

    public CheckResult check(MonitoredResource resource) {
        int timeoutMs = resource.getTimeoutSeconds() != null && resource.getTimeoutSeconds() > 0
                ? resource.getTimeoutSeconds() * 1000 : DEFAULT_TIMEOUT_MS;
        InstantCheckExecutionResult outcome = probe(resource.getTarget(), resource.getDnsRecordType(),
                resource.getDnsExpectedValue(), timeoutMs);
        CheckResult saved = checkResultRepository.save(CheckResult.builder()
                .resource(resource)
                .status(outcome.status())
                .checkedAt(applicationTimeService.now())
                .message(outcome.message())
                .errorCode(outcome.errorCode())
                .latencyMs(outcome.latencyMs())
                .dnsResolutionMs(outcome.latencyMs())
                .build());
        metricsService.recordCheckResult(saved);
        outageService.evaluate(resource);
        resourceStatusStreamService.publishResourceUpdate(resource);
        return saved;
    }

    /** "A", "AAAA" or "ANY"; anything else means ANY. */
    static String normalizeType(String recordType) {
        String type = recordType == null ? "" : recordType.trim().toUpperCase(Locale.ROOT);
        return "A".equals(type) || "AAAA".equals(type) ? type : "ANY";
    }

    /** Expected addresses (comma or whitespace separated) that are not among the resolved ones. */
    static List<String> missingExpected(String expected, List<String> resolved) {
        List<String> missing = new ArrayList<>();
        if (expected == null || expected.isBlank()) {
            return missing;
        }
        for (String value : expected.split("[,\\s]+")) {
            if (value.isBlank()) {
                continue;
            }
            String normalized = normalizeAddress(value);
            if (!resolved.contains(normalized)) {
                missing.add(value);
            }
        }
        return missing;
    }

    /** Canonical text of an IP literal so "2001:DB8::1" matches "2001:db8:0:0:0:0:0:1". Others are lower-cased. */
    private static String normalizeAddress(String value) {
        String trimmed = value.trim().toLowerCase(Locale.ROOT);
        boolean literal = trimmed.matches("[0-9.]+") || trimmed.contains(":");
        if (literal) {
            try {
                return InetAddress.getByName(trimmed).getHostAddress().toLowerCase(Locale.ROOT);
            } catch (UnknownHostException ignored) {
                // fall through
            }
        }
        return trimmed;
    }

    private static InstantCheckExecutionResult result(CheckStatus status, String message, String code, long startedNanos) {
        return InstantCheckExecutionResult.builder().status(status).message(message).errorCode(code)
                .latencyMs((System.nanoTime() - startedNanos) / 1_000_000).build();
    }
}
