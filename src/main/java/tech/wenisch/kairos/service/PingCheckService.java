package tech.wenisch.kairos.service;

import java.net.InetAddress;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tech.wenisch.kairos.dto.InstantCheckExecutionResult;
import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.repository.CheckResultRepository;

/**
 * Host reachability. The JDK sends an ICMP echo when the process may open raw sockets and
 * otherwise tries a TCP connection to port 7, so containers without NET_RAW get a weaker test.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PingCheckService {

    static final int DEFAULT_TIMEOUT_MS = 5_000;

    private final CheckResultRepository checkResultRepository;
    private final ResourceStatusStreamService resourceStatusStreamService;
    private final OutageService outageService;
    private final MetricsService metricsService;
    private final ApplicationTimeService applicationTimeService;

    public InstantCheckExecutionResult probe(String target) {
        return probe(target, DEFAULT_TIMEOUT_MS);
    }

    InstantCheckExecutionResult probe(String target, int timeoutMs) {
        long started = System.nanoTime();
        String host = target == null ? "" : target.trim();
        if (host.isEmpty()) {
            return InstantCheckExecutionResult.builder().status(CheckStatus.NOT_AVAILABLE)
                    .message("No host configured").errorCode("INVALID_TARGET").latencyMs(0L).build();
        }
        try {
            boolean reachable = BoundedCall.run(() -> InetAddress.getByName(host).isReachable(timeoutMs), timeoutMs + 1_000L);
            long elapsed = (System.nanoTime() - started) / 1_000_000;
            return InstantCheckExecutionResult.builder()
                    .status(reachable ? CheckStatus.AVAILABLE : CheckStatus.NOT_AVAILABLE)
                    .message(reachable ? "Host " + host + " is reachable" : "Host " + host + " did not answer within " + timeoutMs + " ms")
                    .errorCode(reachable ? null : "NO_REPLY")
                    .latencyMs(elapsed)
                    .build();
        } catch (java.net.UnknownHostException ex) {
            return InstantCheckExecutionResult.builder().status(CheckStatus.NOT_AVAILABLE)
                    .message("Unknown host: " + host).errorCode("DNS_ERROR")
                    .latencyMs((System.nanoTime() - started) / 1_000_000).build();
        } catch (Exception ex) {
            return InstantCheckExecutionResult.builder().status(CheckFailureClassifier.resolveStatus(ex))
                    .message(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage())
                    .errorCode("CONNECTION_ERROR")
                    .latencyMs((System.nanoTime() - started) / 1_000_000).build();
        }
    }

    public CheckResult check(MonitoredResource resource) {
        int timeoutMs = resource.getTimeoutSeconds() != null && resource.getTimeoutSeconds() > 0
                ? resource.getTimeoutSeconds() * 1000 : DEFAULT_TIMEOUT_MS;
        InstantCheckExecutionResult outcome = probe(resource.getTarget(), timeoutMs);
        CheckResult saved = checkResultRepository.save(CheckResult.builder()
                .resource(resource)
                .status(outcome.status())
                .checkedAt(applicationTimeService.now())
                .message(outcome.message())
                .errorCode(outcome.errorCode())
                .latencyMs(outcome.latencyMs())
                .build());
        metricsService.recordCheckResult(saved);
        outageService.evaluate(resource);
        resourceStatusStreamService.publishResourceUpdate(resource);
        return saved;
    }
}
