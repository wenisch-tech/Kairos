package tech.wenisch.kairos.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import tech.wenisch.kairos.ha.ClusterCoordinator;
import tech.wenisch.kairos.repository.AnnouncementRepository;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.NotificationPolicyRepository;
import tech.wenisch.kairos.repository.OutageRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;
import tech.wenisch.kairos.service.channel.NotificationMessageFactory;

/** With several replicas only the leader runs the periodic jobs; a follower must not touch the database for them. */
class FollowerBackgroundJobsTest {

    private final ClusterCoordinator follower = followerCoordinator();
    private final ApplicationTimeService time = mock(ApplicationTimeService.class);

    private static ClusterCoordinator followerCoordinator() {
        ClusterCoordinator coordinator = mock(ClusterCoordinator.class);
        when(coordinator.isLeader()).thenReturn(false);
        return coordinator;
    }

    @Test
    void outageRetentionIsSkipped() {
        OutageRepository outages = mock(OutageRepository.class);
        ResourceTypeConfigRepository configs = mock(ResourceTypeConfigRepository.class);

        new OutageRetentionService(outages, configs, time, follower).cleanupOutages();

        verifyNoInteractions(outages, configs);
    }

    @Test
    void checkHistoryRetentionIsSkipped() {
        CheckResultRepository results = mock(CheckResultRepository.class);
        ResourceTypeConfigRepository configs = mock(ResourceTypeConfigRepository.class);

        new CheckHistoryRetentionService(results, configs, time, follower).cleanupCheckHistory();

        verifyNoInteractions(results, configs);
    }

    @Test
    void announcementExpiryIsSkipped() {
        AnnouncementRepository announcements = mock(AnnouncementRepository.class);

        new AnnouncementService(announcements, time, follower).deactivateExpiredAnnouncements();

        verifyNoInteractions(announcements);
    }

    @Test
    void deferredNotificationsAreSkipped() {
        NotificationPolicyRepository policies = mock(NotificationPolicyRepository.class);
        OutageRepository outages = mock(OutageRepository.class);
        OutageNotificationLogService log = mock(OutageNotificationLogService.class);

        new NotificationDispatchService(policies, mock(EmailNotificationService.class),
                mock(WebhookNotificationService.class), mock(DiscordNotificationService.class),
                mock(GitLabNotificationService.class), mock(MattermostNotificationService.class),
                mock(MonitoredResourceRepository.class), outages, log,
                new NotificationMessageFactory(time), time, List.of(), follower)
                .sendDeferredOutageNotifications();

        verifyNoInteractions(policies, outages, log);
    }
}
