package tech.wenisch.kairos.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationEvent;
import tech.wenisch.kairos.entity.NotificationPolicy;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationScopeType;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceCertificate;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.NotificationPolicyRepository;
import tech.wenisch.kairos.repository.OutageRepository;
import tech.wenisch.kairos.entity.NotificationProviderType;
import tech.wenisch.kairos.service.channel.ChannelNotifier;
import tech.wenisch.kairos.service.channel.NotificationMessageFactory;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationDispatchService {

    private final NotificationPolicyRepository notificationPolicyRepository;
    private final EmailNotificationService emailNotificationService;
    private final WebhookNotificationService webhookNotificationService;
    private final DiscordNotificationService discordNotificationService;
    private final GitLabNotificationService gitLabNotificationService;
    private final MattermostNotificationService mattermostNotificationService;
    private final MonitoredResourceRepository monitoredResourceRepository;
    private final OutageRepository outageRepository;
    private final OutageNotificationLogService outageNotificationLogService;
    private final NotificationMessageFactory messageFactory;
    private final ApplicationTimeService applicationTimeService;
    private final List<ChannelNotifier> channelNotifiers;

    private Map<NotificationProviderType, ChannelNotifier> notifiersByType() {
        Map<NotificationProviderType, ChannelNotifier> map = new EnumMap<>(NotificationProviderType.class);
        channelNotifiers.forEach(n -> map.put(n.type(), n));
        return map;
    }

    @Transactional(readOnly = true)
    public void dispatch(NotificationEvent event, Outage outage, MonitoredResource resource) {
        List<NotificationPolicy> policies = switch (event) {
            case OUTAGE_STARTED -> notificationPolicyRepository.findAllByNotifyOnOutageStartedTrue();
            case OUTAGE_ENDED   -> notificationPolicyRepository.findAllByNotifyOnOutageEndedTrue();
        };

        for (NotificationPolicy policy : policies) {
            if (!matchesScope(policy, resource)) {
                continue;
            }
            if (policy.tracksStarts()) {
                if (event == NotificationEvent.OUTAGE_STARTED) {
                    // Sent now only if allowed now. Otherwise the sweeper sends it once the delay or quiet period is over.
                    if (!startAllowedNow(policy, outage)) {
                        continue;
                    }
                    if (!claim(policy, outage)) {
                        continue;
                    }
                } else if (policy.isNotifyOnOutageStarted()
                        && !outageNotificationLogService.wasStartReported(policy.getId(), outage.getId())) {
                    // The outage ended before it was ever reported (flap), so there is nothing to resolve.
                    log.debug("Not reporting recovery of outage {}: policy '{}' never reported its start",
                            outage.getId(), policy.getName());
                    continue;
                }
            }
            sendOutage(policy, event, outage, resource);
        }
    }

    private void sendOutage(NotificationPolicy policy, NotificationEvent event, Outage outage, MonitoredResource resource) {
        NotificationProvider provider = policy.getProvider();
        try {
            switch (provider.getType()) {
                case EMAIL   -> emailNotificationService.sendOutageNotification(provider, event, outage, resource);
                case WEBHOOK -> webhookNotificationService.sendOutageNotification(provider, event, outage, resource);
                case DISCORD -> discordNotificationService.sendOutageNotification(provider, event, outage, resource);
                case GITLAB  -> gitLabNotificationService.sendOutageNotification(provider, event, outage, resource);
                case MATTERMOST -> mattermostNotificationService.sendOutageNotification(provider, event, outage, resource);
                case SLACK, TEAMS, TELEGRAM, PAGERDUTY -> channelNotifier(provider)
                        .send(provider, messageFactory.outage(event, outage, resource), resource);
            }
        } catch (Exception e) {
            log.error("Notification dispatch failed for policy '{}' (provider '{}', event {}): {}",
                    policy.getName(), provider.getName(), event, e.getMessage());
        }
    }

    private ChannelNotifier channelNotifier(NotificationProvider provider) {
        ChannelNotifier notifier = notifiersByType().get(provider.getType());
        if (notifier == null) {
            throw new IllegalStateException("No notifier for provider type " + provider.getType());
        }
        return notifier;
    }

    private boolean claim(NotificationPolicy policy, Outage outage) {
        try {
            return outageNotificationLogService.claimStart(policy.getId(), outage.getId());
        } catch (RuntimeException ex) {
            // Lost a race with the sweeper or another check worker, which reports it instead.
            return false;
        }
    }

    /** The delay has passed and the policy is not in its quiet period. */
    boolean startAllowedNow(NotificationPolicy policy, Outage outage) {
        LocalDateTime now = applicationTimeService.now();
        if (outage.getStartDate() != null
                && outage.getStartDate().plusSeconds(Math.max(0, policy.getStartDelaySeconds())).isAfter(now)) {
            return false;
        }
        LocalTime local = applicationTimeService.toDisplayTime(now).toLocalTime();
        return !QuietHours.isQuiet(policy, local);
    }

    /**
     * Reports outages whose notification was held back by a start delay or quiet period, once
     * that is over and the outage is still ongoing.
     */
    @Scheduled(fixedDelay = 10_000, initialDelay = 20_000)
    @Transactional
    public void sendDeferredOutageNotifications() {
        List<NotificationPolicy> tracked = notificationPolicyRepository.findAllByNotifyOnOutageStartedTrue().stream()
                .filter(NotificationPolicy::tracksStarts).toList();
        if (tracked.isEmpty()) {
            return;
        }
        for (Outage outage : outageRepository.findAllActiveWithResource()) {
            for (NotificationPolicy policy : tracked) {
                if (!matchesScope(policy, outage.getResource()) || !startAllowedNow(policy, outage)) {
                    continue;
                }
                if (outageNotificationLogService.wasStartReported(policy.getId(), outage.getId())
                        || !claim(policy, outage)) {
                    continue;
                }
                sendOutage(policy, NotificationEvent.OUTAGE_STARTED, outage, outage.getResource());
            }
        }
    }

    @Transactional(readOnly = true)
    public void dispatchCertificateExpiry(Long resourceId, ResourceCertificate certificate) {
        // Reload so that the lazy groups are available on check worker threads.
        MonitoredResource resource = monitoredResourceRepository.findById(resourceId).orElse(null);
        if (resource == null) {
            return;
        }
        for (NotificationPolicy policy : notificationPolicyRepository.findAllByNotifyOnCertificateExpiringTrue()) {
            if (!matchesScope(policy, resource)) {
                continue;
            }
            NotificationProvider provider = policy.getProvider();
            try {
                switch (provider.getType()) {
                    case EMAIL   -> emailNotificationService.sendCertificateExpiryNotification(provider, resource, certificate);
                    case WEBHOOK -> webhookNotificationService.sendCertificateExpiryNotification(provider, resource, certificate);
                    case DISCORD -> discordNotificationService.sendCertificateExpiryNotification(provider, resource, certificate);
                    case GITLAB  -> gitLabNotificationService.sendCertificateExpiryNotification(provider, resource, certificate);
                    case MATTERMOST -> mattermostNotificationService.sendCertificateExpiryNotification(provider, resource, certificate);
                    case SLACK, TEAMS, TELEGRAM, PAGERDUTY -> channelNotifier(provider)
                            .send(provider, messageFactory.certificate(resource, certificate), resource);
                }
            } catch (Exception e) {
                log.error("Certificate expiry notification failed for policy '{}' (provider '{}'): {}",
                        policy.getName(), provider.getName(), e.getMessage());
            }
        }
    }

    public void testProvider(NotificationProvider provider) {
        switch (provider.getType()) {
            case EMAIL   -> emailNotificationService.sendTestNotification(provider);
            case WEBHOOK -> webhookNotificationService.sendTestNotification(provider);
            case DISCORD -> discordNotificationService.sendTestNotification(provider);
            case MATTERMOST -> mattermostNotificationService.sendTestNotification(provider);
            case SLACK, TEAMS, TELEGRAM, PAGERDUTY -> channelNotifier(provider).send(provider, messageFactory.test(), null);
            case GITLAB  -> { try { gitLabNotificationService.sendTestNotification(provider); } catch (Exception e) { throw new RuntimeException(e); } }
        }
    }

    private boolean matchesScope(NotificationPolicy policy, MonitoredResource resource) {
        if (policy.getScopeType() == NotificationScopeType.ALL) {
            return true;
        }
        // SCOPED: resource is in scopedResources OR any resource group overlaps with scopedGroups
        if (policy.getScopedResources().contains(resource)) {
            return true;
        }
        Set<Long> policyGroupIds = policy.getScopedGroups().stream()
                .map(ResourceGroup::getId)
                .collect(Collectors.toSet());
        return resource.getGroups().stream()
                .anyMatch(g -> policyGroupIds.contains(g.getId()));
    }
}
