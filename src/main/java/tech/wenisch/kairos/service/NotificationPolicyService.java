package tech.wenisch.kairos.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationPolicy;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationScopeType;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.NotificationPolicyRepository;
import tech.wenisch.kairos.repository.NotificationProviderRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class NotificationPolicyService {

    private final NotificationPolicyRepository notificationPolicyRepository;
    private final NotificationProviderRepository notificationProviderRepository;
    private final ResourceGroupRepository resourceGroupRepository;
    private final MonitoredResourceRepository monitoredResourceRepository;
    private final tech.wenisch.kairos.repository.OutageNotificationLogRepository outageNotificationLogRepository;
    private final tech.wenisch.kairos.repository.OutageRepository outageRepository;
    private final OutageNotificationLogService outageNotificationLogService;

    public List<NotificationPolicy> findAll() {
        return notificationPolicyRepository.findAll();
    }

    public Optional<NotificationPolicy> findById(Long id) {
        return notificationPolicyRepository.findById(id);
    }

    public NotificationPolicy save(NotificationPolicy policy, Long providerId,
                                   List<Long> scopedGroupIds, List<Long> scopedResourceIds) {
        return save(policy, providerId, scopedGroupIds, scopedResourceIds, false);
    }

    /**
     * @param reportExistingOutagesAsSent true when the policy just started holding starts back
     *        (new policy, or damping switched on). Outages that are ongoing now are then treated as
     *        already reported, so enabling a delay does not flood the channel with old outages.
     */
    @Transactional
    public NotificationPolicy save(NotificationPolicy policy, Long providerId,
                                   List<Long> scopedGroupIds, List<Long> scopedResourceIds,
                                   boolean reportExistingOutagesAsSent) {
        NotificationProvider provider = notificationProviderRepository.findById(providerId)
                .orElseThrow(() -> new IllegalArgumentException("Provider not found: " + providerId));
        policy.setProvider(provider);

        Set<ResourceGroup> groups = new HashSet<>();
        Set<MonitoredResource> resources = new HashSet<>();
        if (policy.getScopeType() == NotificationScopeType.SCOPED) {
            if (scopedGroupIds != null) {
                groups.addAll(resourceGroupRepository.findAllById(scopedGroupIds));
            }
            if (scopedResourceIds != null) {
                resources.addAll(monitoredResourceRepository.findAllById(scopedResourceIds));
            }
        }
        policy.setScopedGroups(groups);
        policy.setScopedResources(resources);

        NotificationPolicy saved = notificationPolicyRepository.save(policy);
        if (reportExistingOutagesAsSent && saved.tracksStarts() && saved.isNotifyOnOutageStarted()) {
            for (Outage outage : outageRepository.findAllActiveWithResource()) {
                if (saved.covers(outage.getResource())) {
                    outageNotificationLogService.markReported(saved.getId(), outage.getId());
                }
            }
        }
        return saved;
    }

    @Transactional
    public void delete(Long id) {
        outageNotificationLogRepository.deleteByPolicyId(id);
        notificationPolicyRepository.deleteById(id);
    }
}
