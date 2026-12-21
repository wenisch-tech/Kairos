package tech.wenisch.kairos.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import tech.wenisch.kairos.entity.MaintenanceRecurrence;
import tech.wenisch.kairos.entity.MaintenanceWindow;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationScopeType;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.repository.MaintenanceWindowRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;

class MaintenanceWindowServiceTest {

    private static final ZoneId UTC = ZoneId.of("UTC");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 17, 10, 0);

    private MaintenanceWindowRepository windows;
    private MonitoredResourceRepository resources;
    private ApplicationTimeService time;
    private MaintenanceWindowService service;

    @BeforeEach
    void setUp() {
        windows = mock(MaintenanceWindowRepository.class);
        resources = mock(MonitoredResourceRepository.class);
        time = mock(ApplicationTimeService.class);
        when(time.now()).thenReturn(NOW);
        when(time.zoneId()).thenReturn(UTC);
        service = new MaintenanceWindowService(windows, mock(ResourceGroupRepository.class), resources,
                mock(CheckResultRepository.class), time, mock(MetricsService.class),
                mock(ResourceStatusStreamService.class));
    }

    private static MaintenanceWindow window(LocalDateTime start, LocalDateTime end, MaintenanceRecurrence recurrence) {
        return MaintenanceWindow.builder().name("w").startAt(start).endAt(end).recurrence(recurrence).build();
    }

    @Test
    void oneOffWindowIsHalfOpen() {
        MaintenanceWindow w = window(NOW, NOW.plusHours(1), MaintenanceRecurrence.NONE);
        assertThat(MaintenanceWindowService.isOngoing(w, NOW.minusSeconds(1), UTC)).isFalse();
        assertThat(MaintenanceWindowService.isOngoing(w, NOW, UTC)).isTrue();
        assertThat(MaintenanceWindowService.isOngoing(w, NOW.plusMinutes(59), UTC)).isTrue();
        assertThat(MaintenanceWindowService.isOngoing(w, NOW.plusHours(1), UTC)).isFalse();
    }

    @Test
    void dailyWindowRepeatsAndSpansMidnight() {
        MaintenanceWindow w = window(LocalDateTime.of(2026, 12, 1, 23, 0), LocalDateTime.of(2026, 12, 2, 1, 0),
                MaintenanceRecurrence.DAILY);
        assertThat(MaintenanceWindowService.isOngoing(w, LocalDateTime.of(2026, 12, 17, 23, 30), UTC)).isTrue();
        assertThat(MaintenanceWindowService.isOngoing(w, LocalDateTime.of(2026, 12, 18, 0, 30), UTC)).isTrue();
        assertThat(MaintenanceWindowService.isOngoing(w, LocalDateTime.of(2026, 12, 18, 1, 0), UTC)).isFalse();
        assertThat(MaintenanceWindowService.isOngoing(w, LocalDateTime.of(2026, 12, 17, 12, 0), UTC)).isFalse();
        assertThat(MaintenanceWindowService.isOngoing(w, LocalDateTime.of(2026, 11, 30, 23, 30), UTC)).isFalse();
    }

    @Test
    void weeklyWindowOnlyMatchesItsWeekday() {
        // 2026-12-17 is a Thursday.
        MaintenanceWindow w = window(LocalDateTime.of(2026, 12, 3, 9, 0), LocalDateTime.of(2026, 12, 3, 11, 0),
                MaintenanceRecurrence.WEEKLY);
        assertThat(MaintenanceWindowService.isOngoing(w, NOW, UTC)).isTrue();
        assertThat(MaintenanceWindowService.isOngoing(w, NOW.plusDays(1), UTC)).isFalse();
        assertThat(MaintenanceWindowService.isOngoing(w, NOW.plusDays(7), UTC)).isTrue();
    }

    @Test
    void recurringWindowKeepsLocalTimeAcrossDaylightSaving() {
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        // 02:00-03:00 Berlin in winter = 01:00-02:00 UTC; in summer the same local slot is 00:00-01:00 UTC.
        MaintenanceWindow w = window(LocalDateTime.of(2026, 1, 10, 1, 0), LocalDateTime.of(2026, 1, 10, 2, 0),
                MaintenanceRecurrence.DAILY);
        assertThat(MaintenanceWindowService.isOngoing(w, LocalDateTime.of(2026, 7, 10, 0, 30), berlin)).isTrue();
        assertThat(MaintenanceWindowService.isOngoing(w, LocalDateTime.of(2026, 7, 10, 1, 30), berlin)).isFalse();
    }

    @Test
    void allScopeCoversEveryResource() {
        MaintenanceWindow w = window(NOW, NOW.plusHours(1), MaintenanceRecurrence.NONE);
        when(windows.findByActiveTrue()).thenReturn(List.of(w));
        assertThat(service.findActiveFor(MonitoredResource.builder().id(1L).build())).contains(w);
    }

    @Test
    void scopedWindowCoversListedResourcesAndTheirGroupsOnly() {
        ResourceGroup group = new ResourceGroup();
        group.setId(5L);
        MonitoredResource direct = MonitoredResource.builder().id(1L).build();
        MonitoredResource viaGroup = MonitoredResource.builder().id(2L).build();
        viaGroup.getGroups().add(group);
        MonitoredResource other = MonitoredResource.builder().id(3L).build();

        MaintenanceWindow w = window(NOW, NOW.plusHours(1), MaintenanceRecurrence.NONE);
        w.setScopeType(NotificationScopeType.SCOPED);
        w.setScopedResources(Set.of(direct));
        w.setScopedGroups(Set.of(group));
        when(windows.findByActiveTrue()).thenReturn(List.of(w));
        for (MonitoredResource r : List.of(direct, viaGroup, other)) {
            when(resources.findById(r.getId())).thenReturn(Optional.of(r));
        }

        assertThat(service.findActiveFor(direct)).contains(w);
        assertThat(service.findActiveFor(viaGroup)).contains(w);
        assertThat(service.findActiveFor(other)).isEmpty();
    }

    @Test
    void scopedWindowAlsoCoversResourcesInSubgroups() {
        ResourceGroup parent = new ResourceGroup();
        parent.setId(5L);
        ResourceGroup child = new ResourceGroup();
        child.setId(6L);
        child.setParent(parent);
        MonitoredResource inChild = MonitoredResource.builder().id(1L).build();
        inChild.getGroups().add(child);

        MaintenanceWindow w = window(NOW, NOW.plusHours(1), MaintenanceRecurrence.NONE);
        w.setScopeType(NotificationScopeType.SCOPED);
        w.setScopedGroups(Set.of(parent));
        when(windows.findByActiveTrue()).thenReturn(List.of(w));
        when(resources.findById(1L)).thenReturn(Optional.of(inChild));

        assertThat(service.findActiveFor(inChild)).contains(w);
    }

    @Test
    void windowOutsideItsTimeIsIgnored() {
        when(windows.findByActiveTrue()).thenReturn(List.of(window(NOW.plusDays(1), NOW.plusDays(2), MaintenanceRecurrence.NONE)));
        assertThat(service.findActiveFor(MonitoredResource.builder().id(1L).build())).isEmpty();
    }

    @Test
    void rejectsInvalidWindows() {
        MaintenanceWindow backwards = window(NOW, NOW.minusHours(1), MaintenanceRecurrence.NONE);
        assertThatThrownBy(() -> service.save(backwards, null, null)).isInstanceOf(IllegalArgumentException.class);
        MaintenanceWindow tooLongDaily = window(NOW, NOW.plusHours(25), MaintenanceRecurrence.DAILY);
        assertThatThrownBy(() -> service.save(tooLongDaily, null, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
