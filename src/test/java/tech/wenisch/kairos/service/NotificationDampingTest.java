package tech.wenisch.kairos.service;

import tech.wenisch.kairos.ha.LocalClusterCoordinator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationEvent;
import tech.wenisch.kairos.entity.NotificationPolicy;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationProviderType;
import tech.wenisch.kairos.entity.Outage;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.NotificationPolicyRepository;
import tech.wenisch.kairos.repository.OutageRepository;
import tech.wenisch.kairos.service.channel.ChannelNotifier;
import tech.wenisch.kairos.service.channel.NotificationMessage;
import tech.wenisch.kairos.service.channel.NotificationMessageFactory;

/** Start delay (flap damping) and quiet hours of notification policies. */
class NotificationDampingTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 17, 12, 0);

    private NotificationPolicyRepository policies;
    private OutageRepository outages;
    private OutageNotificationLogService log;
    private ApplicationTimeService time;
    private ChannelNotifier slack;
    private NotificationDispatchService service;

    private MonitoredResource resource;
    private NotificationProvider provider;

    @BeforeEach
    void setUp() {
        policies = mock(NotificationPolicyRepository.class);
        outages = mock(OutageRepository.class);
        log = mock(OutageNotificationLogService.class);
        time = mock(ApplicationTimeService.class);
        when(time.now()).thenReturn(NOW);
        when(time.toDisplayTime(any(LocalDateTime.class))).thenAnswer(i -> i.getArgument(0));
        slack = mock(ChannelNotifier.class);
        when(slack.type()).thenReturn(NotificationProviderType.SLACK);

        service = new NotificationDispatchService(policies, mock(EmailNotificationService.class),
                mock(WebhookNotificationService.class), mock(DiscordNotificationService.class),
                mock(GitLabNotificationService.class), mock(MattermostNotificationService.class),
                mock(MonitoredResourceRepository.class), outages, log,
                new NotificationMessageFactory(time), time, List.of(slack), new LocalClusterCoordinator());

        resource = MonitoredResource.builder().id(1L).name("db").target("db:5432").resourceType(ResourceType.TCP).build();
        provider = NotificationProvider.builder().id(9L).name("ops").type(NotificationProviderType.SLACK)
                .slackWebhookUrl("https://hooks.example/x").build();
    }

    private NotificationPolicy policy(long id, int delaySeconds) {
        return NotificationPolicy.builder().id(id).name("p" + id).provider(provider)
                .notifyOnOutageStarted(true).notifyOnOutageEnded(true).startDelaySeconds(delaySeconds).build();
    }

    private Outage outage(long id, LocalDateTime start) {
        return Outage.builder().id(id).resource(resource).startDate(start).active(true).build();
    }

    private void registerPolicies(NotificationPolicy... all) {
        when(policies.findAllByNotifyOnOutageStartedTrue()).thenReturn(List.of(all));
        when(policies.findAllByNotifyOnOutageEndedTrue()).thenReturn(List.of(all));
    }

    @Test
    void policyWithoutDampingSendsStartAndEndImmediately() {
        registerPolicies(policy(1, 0));
        Outage outage = outage(5, NOW.minusSeconds(1));

        service.dispatch(NotificationEvent.OUTAGE_STARTED, outage, resource);
        service.dispatch(NotificationEvent.OUTAGE_ENDED, outage, resource);

        verify(slack, times(2)).send(eq(provider), any(NotificationMessage.class), eq(resource));
        verify(log, never()).claimStart(any(), any());
    }

    @Test
    void delayedPolicyHoldsAYoungOutageBack() {
        registerPolicies(policy(1, 120));

        service.dispatch(NotificationEvent.OUTAGE_STARTED, outage(5, NOW.minusSeconds(30)), resource);

        verify(slack, never()).send(any(), any(), any());
        verify(log, never()).claimStart(any(), any());
    }

    @Test
    void delayedPolicySendsOnceTheDelayHasPassedAndOnlyOnce() {
        registerPolicies(policy(1, 60));
        when(log.claimStart(1L, 5L)).thenReturn(true);

        service.dispatch(NotificationEvent.OUTAGE_STARTED, outage(5, NOW.minusSeconds(90)), resource);
        verify(slack, times(1)).send(any(), any(), any());

        // Another worker or the sweeper already claimed it.
        when(log.claimStart(1L, 6L)).thenReturn(false);
        service.dispatch(NotificationEvent.OUTAGE_STARTED, outage(6, NOW.minusSeconds(90)), resource);
        verify(slack, times(1)).send(any(), any(), any());
    }

    @Test
    void lostClaimRaceIsNotAnError() {
        registerPolicies(policy(1, 0).toBuilder().quietHoursEnabled(true)
                .quietStart(LocalTime.of(0, 0)).quietEnd(LocalTime.of(1, 0)).build());
        when(log.claimStart(any(), any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("dup"));

        service.dispatch(NotificationEvent.OUTAGE_STARTED, outage(5, NOW.minusSeconds(90)), resource);

        verify(slack, never()).send(any(), any(), any());
    }

    @Test
    void recoveryIsOnlyReportedForOutagesThatWereReported() {
        registerPolicies(policy(1, 60));
        Outage reported = outage(5, NOW.minusMinutes(5));
        Outage flap = outage(6, NOW.minusSeconds(20));
        when(log.wasStartReported(1L, 5L)).thenReturn(true);
        when(log.wasStartReported(1L, 6L)).thenReturn(false);

        service.dispatch(NotificationEvent.OUTAGE_ENDED, flap, resource);
        verify(slack, never()).send(any(), any(), any());

        service.dispatch(NotificationEvent.OUTAGE_ENDED, reported, resource);
        verify(slack, times(1)).send(any(), any(), any());
    }

    @Test
    void quietHoursHoldBackStartsButNotRecoveriesOfReportedOutages() {
        NotificationPolicy quiet = policy(1, 0).toBuilder().quietHoursEnabled(true)
                .quietStart(LocalTime.of(11, 0)).quietEnd(LocalTime.of(13, 0)).build();
        registerPolicies(quiet);
        Outage outage = outage(5, NOW.minusMinutes(1));

        service.dispatch(NotificationEvent.OUTAGE_STARTED, outage, resource);
        verify(slack, never()).send(any(), any(), any());

        when(log.wasStartReported(1L, 5L)).thenReturn(true);
        service.dispatch(NotificationEvent.OUTAGE_ENDED, outage, resource);
        verify(slack, times(1)).send(any(), any(), any());
    }

    @Test
    void sweeperReportsAnOutageWhoseDelayHasPassed() {
        NotificationPolicy delayed = policy(1, 60);
        registerPolicies(delayed);
        Outage old = outage(5, NOW.minusMinutes(10));
        Outage young = outage(6, NOW.minusSeconds(10));
        when(outages.findAllActiveWithResource()).thenReturn(List.of(old, young));
        when(log.claimStart(1L, 5L)).thenReturn(true);

        service.sendDeferredOutageNotifications();

        verify(slack, times(1)).send(eq(provider), any(NotificationMessage.class), eq(resource));
        verify(log, never()).claimStart(1L, 6L);
    }

    @Test
    void sweeperDoesNothingWithoutTrackingPoliciesAndSkipsReportedOutages() {
        registerPolicies(policy(1, 0));
        service.sendDeferredOutageNotifications();
        verify(outages, never()).findAllActiveWithResource();

        registerPolicies(policy(2, 30));
        when(outages.findAllActiveWithResource()).thenReturn(List.of(outage(5, NOW.minusMinutes(10))));
        when(log.wasStartReported(2L, 5L)).thenReturn(true);
        service.sendDeferredOutageNotifications();
        verify(slack, never()).send(any(), any(), any());
    }

    @Test
    void policyTracksStartsOnlyWhenItCanHoldThemBack() {
        assertThat(policy(1, 0).tracksStarts()).isFalse();
        assertThat(policy(1, 5).tracksStarts()).isTrue();
        assertThat(policy(1, 0).toBuilder().quietHoursEnabled(true).build().tracksStarts()).isFalse();
        assertThat(policy(1, 0).toBuilder().quietHoursEnabled(true)
                .quietStart(LocalTime.of(1, 0)).quietEnd(LocalTime.of(2, 0)).build().tracksStarts()).isTrue();
    }
}
