package tech.wenisch.kairos.service;

import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import tech.wenisch.kairos.dto.InstantCheckExecutionResult;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
public class InstantCheckService {

    private final ResourceTypeConfigRepository resourceTypeConfigRepository;
    private final HttpCheckService httpCheckService;
    private final DockerCheckService dockerCheckService;
    private final TcpCheckService tcpCheckService;
    private final PingCheckService pingCheckService;
    private final DnsCheckService dnsCheckService;

    public InstantCheckSettings getSettings() {
        List<ResourceTypeConfig> configs = resourceTypeConfigRepository.findAll();
        if (configs.isEmpty()) {
            return new InstantCheckSettings(false, false, false, "*");
        }

        ResourceTypeConfig first = configs.get(0);
        String allowedDomains = first.getInstantCheckAllowedDomains();
        if (allowedDomains == null || allowedDomains.isBlank()) {
            allowedDomains = "*";
        }

        return new InstantCheckSettings(
                configs.stream().anyMatch(ResourceTypeConfig::isInstantCheckEnabled),
                configs.stream().anyMatch(ResourceTypeConfig::isInstantCheckAllowPublic),
                configs.stream().anyMatch(ResourceTypeConfig::isInstantCheckUseStoredAuth),
                allowedDomains
        );
    }

    public boolean isAllowedForRequest(Authentication authentication) {
        InstantCheckSettings settings = getSettings();
        return settings.enabled() && (settings.allowPublic() || isAuthenticated(authentication));
    }

    public boolean isTargetAllowed(String target, String allowedDomainPatterns) {
        List<String> patterns = parseAllowedPatterns(allowedDomainPatterns);
        return !patterns.isEmpty() && TargetAllowList.allows(target, patterns);
    }

    /** Checks the target against the currently configured domain rules. */
    public boolean isTargetAllowed(String target) {
        return isTargetAllowed(target, getSettings().allowedDomains());
    }

    public InstantCheckExecutionResult runInstantCheck(ResourceType resourceType,
                                                       String target,
                                                       boolean skipTls,
                                                       boolean useStoredAuth) {
        if (resourceType == ResourceType.DOCKER) {
            return dockerCheckService.probe(target, skipTls, useStoredAuth);
        }
        if (resourceType == ResourceType.TCP) {
            return tcpCheckService.probe(target, skipTls, useStoredAuth);
        }
        if (resourceType == ResourceType.PING) {
            return pingCheckService.probe(target);
        }
        if (resourceType == ResourceType.DNS) {
            return dnsCheckService.probe(target);
        }
        if (resourceType == ResourceType.HEARTBEAT) {
            return tech.wenisch.kairos.dto.InstantCheckExecutionResult.builder()
                    .status(tech.wenisch.kairos.entity.CheckStatus.UNKNOWN)
                    .message("Heartbeat monitors cannot be checked instantly; they wait for the monitored job to report in.")
                    .errorCode("UNSUPPORTED")
                    .latencyMs(0L)
                    .build();
        }
        // A redirect must not lead to a target the domain rules would have refused.
        String allowedDomains = getSettings().allowedDomains();
        return httpCheckService.probe(target, skipTls, useStoredAuth,
                redirect -> isTargetAllowed(redirect.toString(), allowedDomains));
    }

    private boolean isAuthenticated(Authentication authentication) {
        return authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
    }

    private List<String> parseAllowedPatterns(String raw) {
        String normalized = raw == null ? "" : raw.trim();
        if (normalized.isBlank()) {
            return List.of("*");
        }

        List<String> patterns = normalized.lines()
                .map(String::trim)
                .filter(line -> !line.isBlank())
                .toList();

        return patterns.isEmpty() ? List.of("*") : patterns;
    }

    public record InstantCheckSettings(
            boolean enabled,
            boolean allowPublic,
            boolean useStoredAuth,
            String allowedDomains
    ) {
    }
}
