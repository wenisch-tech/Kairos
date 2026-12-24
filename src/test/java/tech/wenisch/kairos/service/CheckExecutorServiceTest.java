package tech.wenisch.kairos.service;

import tech.wenisch.kairos.ha.ClusterCoordinator;
import tech.wenisch.kairos.ha.ClusterLock;
import tech.wenisch.kairos.ha.LeaderChangedEvent;
import tech.wenisch.kairos.ha.LocalClusterCoordinator;
import tech.wenisch.kairos.ha.LocalClusterLock;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.Mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.mockito.junit.jupiter.MockitoExtension;

import tech.wenisch.kairos.entity.DiscoveryServiceType;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.DiscoveryServiceConfigRepository;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceDiscoveryRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

@ExtendWith(MockitoExtension.class)
class CheckExecutorServiceTest {

    @Mock
    private HttpCheckService httpCheckService;

    @Mock
    private DockerCheckService dockerCheckService;

    @Mock
    private TcpCheckService tcpCheckService;

    @Mock
    private PingCheckService pingCheckService;

    @Mock
    private DnsCheckService dnsCheckService;

    @Mock
    private HeartbeatService heartbeatService;

    @Mock
    private DockerRepositorySyncService dockerRepositorySyncService;

    @Mock
    private OpenshiftRouteSyncService openshiftRouteSyncService;

    @Mock
    private ResourceStatusStreamService resourceStatusStreamService;

    @Mock
    private MonitoredResourceRepository resourceRepository;

    @Mock
    private ResourceTypeConfigRepository configRepository;

    @Mock
    private ResourceDiscoveryRepository resourceDiscoveryRepository;

    @Mock
    private DiscoveryServiceConfigRepository discoveryConfigRepository;

    @Mock
    private LiteLlmSyncService liteLlmSyncService;

    @Mock
    private KubernetesIngressSyncService kubernetesIngressSyncService;

    @Mock
    private KubernetesServiceSyncService kubernetesServiceSyncService;

    @Mock
    private CheckAuditService checkAuditService;

    @Mock
    private MaintenanceWindowService maintenanceWindowService;

    private CheckExecutorService checkExecutorService;

    @BeforeEach
    void setUp() {
        checkExecutorService = new CheckExecutorService(
                httpCheckService,
                dockerCheckService,
                tcpCheckService,
                pingCheckService,
                dnsCheckService,
                heartbeatService,
                dockerRepositorySyncService,
                openshiftRouteSyncService,
                liteLlmSyncService,
                kubernetesIngressSyncService,
                kubernetesServiceSyncService,
                resourceStatusStreamService,
                resourceRepository,
                configRepository,
                resourceDiscoveryRepository,
                discoveryConfigRepository,
                checkAuditService,
                maintenanceWindowService,
                new LocalClusterCoordinator(),
                new LocalClusterLock()
        );
    }

    @AfterEach
    void tearDown() {
        checkExecutorService.shutdown();
    }

    @Test
    void runImmediateCheckByIdReturnsFalseWhenNotFound() {
        when(resourceRepository.findById(123L)).thenReturn(Optional.empty());

        boolean result = checkExecutorService.runImmediateCheck(123L);

        assertThat(result).isFalse();
        verifyNoInteractions(httpCheckService, dockerCheckService, tcpCheckService, dockerRepositorySyncService, openshiftRouteSyncService, resourceStatusStreamService);
    }

    @Test
    void runImmediateCheckReturnsFalseForInactiveResource() {
        MonitoredResource inactive = MonitoredResource.builder().id(1L).active(false).resourceType(ResourceType.HTTP).build();

        boolean result = checkExecutorService.runImmediateCheck(inactive);

        assertThat(result).isFalse();
        verifyNoInteractions(httpCheckService, dockerCheckService, tcpCheckService, dockerRepositorySyncService, openshiftRouteSyncService, resourceStatusStreamService);
    }

    @Test
    void runImmediateCheckReturnsFalseWhenTypeMissing() {
        MonitoredResource resource = MonitoredResource.builder().id(2L).active(true).resourceType(null).build();

        boolean result = checkExecutorService.runImmediateCheck(resource);

        assertThat(result).isFalse();
        verifyNoInteractions(httpCheckService, dockerCheckService, tcpCheckService, dockerRepositorySyncService, openshiftRouteSyncService, resourceStatusStreamService);
    }

    @Test
    void runImmediateCheckTriggersHttpCheckAsynchronously() {
        MonitoredResource resource = MonitoredResource.builder()
                .id(3L)
                .name("web")
                .active(true)
                .resourceType(ResourceType.HTTP)
                .build();

        when(configRepository.findByTypeName("HTTP"))
                .thenReturn(Optional.of(ResourceTypeConfig.builder().typeName("HTTP").parallelism(1).build()));

        boolean triggered = checkExecutorService.runImmediateCheck(resource);

        assertThat(triggered).isTrue();
        verify(resourceStatusStreamService, org.mockito.Mockito.timeout(1000)).publishResourceChecking(resource);
        verify(httpCheckService, org.mockito.Mockito.timeout(1000)).check(resource);
        verifyNoInteractions(dockerCheckService, tcpCheckService, dockerRepositorySyncService, openshiftRouteSyncService);
    }

    @Test
    void runImmediateCheckTriggersDockerCheckAsynchronously() {
        MonitoredResource resource = MonitoredResource.builder()
                .id(4L)
                .name("image")
                .active(true)
                .resourceType(ResourceType.DOCKER)
                .build();

        when(configRepository.findByTypeName("DOCKER"))
                .thenReturn(Optional.of(ResourceTypeConfig.builder().typeName("DOCKER").parallelism(1).build()));

        boolean triggered = checkExecutorService.runImmediateCheck(resource);

        assertThat(triggered).isTrue();
        verify(resourceStatusStreamService, org.mockito.Mockito.timeout(1000)).publishResourceChecking(resource);
        verify(dockerCheckService, org.mockito.Mockito.timeout(1000)).check(resource);
        verifyNoInteractions(httpCheckService, tcpCheckService, dockerRepositorySyncService, openshiftRouteSyncService);
    }

    @Test
    void dispatchSkipsTypesWithoutConfig() {
        when(configRepository.findByTypeName("HTTP")).thenReturn(Optional.empty());
        when(configRepository.findByTypeName("DOCKER")).thenReturn(Optional.empty());
        when(discoveryConfigRepository.findByTypeName(DiscoveryServiceType.DOCKER_REPOSITORY.name())).thenReturn(Optional.empty());

        checkExecutorService.dispatch();

        verify(resourceRepository, never()).findByResourceTypeAndActiveTrue(any());
        verifyNoInteractions(httpCheckService, dockerCheckService, tcpCheckService, dockerRepositorySyncService, openshiftRouteSyncService);
    }

    @Test
    void dispatchRunsChecksForDueHttpResources() {
        MonitoredResource resource = MonitoredResource.builder()
                .id(8L)
                .name("api")
                .active(true)
                .resourceType(ResourceType.HTTP)
                .build();

        when(configRepository.findByTypeName("HTTP"))
                .thenReturn(Optional.of(ResourceTypeConfig.builder()
                        .typeName("HTTP")
                        .checkIntervalMinutes(0)
                        .parallelism(1)
                        .build()));
        when(configRepository.findByTypeName("DOCKER")).thenReturn(Optional.empty());
        when(discoveryConfigRepository.findByTypeName(DiscoveryServiceType.DOCKER_REPOSITORY.name())).thenReturn(Optional.empty());
        when(resourceRepository.findByResourceTypeAndActiveTrue(ResourceType.HTTP)).thenReturn(List.of(resource));

        checkExecutorService.dispatch();

        verify(resourceStatusStreamService, org.mockito.Mockito.timeout(1000)).publishResourceChecking(resource);
        verify(httpCheckService, org.mockito.Mockito.timeout(1000)).check(resource);
        verifyNoInteractions(dockerCheckService, tcpCheckService, dockerRepositorySyncService, openshiftRouteSyncService);
    }

    @Test
    void runChecksOnStartupDelegatesToDispatch() {
        when(configRepository.findByTypeName("HTTP")).thenReturn(Optional.empty());
        when(configRepository.findByTypeName("DOCKER")).thenReturn(Optional.empty());
        when(discoveryConfigRepository.findByTypeName(DiscoveryServiceType.DOCKER_REPOSITORY.name())).thenReturn(Optional.empty());

        checkExecutorService.runChecksOnStartup();

        verify(configRepository).findByTypeName(eq("HTTP"));
        verify(configRepository).findByTypeName(eq("DOCKER"));
        verify(discoveryConfigRepository).findByTypeName(eq(DiscoveryServiceType.DOCKER_REPOSITORY.name()));
    }

    @Test
    void shutdownHandlesEmptyExecutorState() {
        checkExecutorService.shutdown();

        verifyNoInteractions(httpCheckService, dockerCheckService, tcpCheckService, dockerRepositorySyncService, openshiftRouteSyncService, resourceStatusStreamService);
    }

    @Test
    void dispatchSchedulesResourcesWithOwnIntervalSeparatelyFromTheirType() throws Exception {
        ResourceTypeConfig config = new ResourceTypeConfig();
        config.setTypeName("HTTP");
        config.setCheckIntervalMinutes(60);
        config.setParallelism(1);
        MonitoredResource custom = MonitoredResource.builder().id(7L).name("custom").target("http://a")
                .active(true).resourceType(ResourceType.HTTP).checkIntervalSeconds(60).build();
        MonitoredResource typeDefault = MonitoredResource.builder().id(8L).name("default").target("http://b")
                .active(true).resourceType(ResourceType.HTTP).build();

        when(configRepository.findByTypeName("HTTP")).thenReturn(Optional.of(config));
        when(configRepository.findByTypeName(org.mockito.ArgumentMatchers.argThat(n -> !"HTTP".equals(n))))
                .thenReturn(Optional.empty());
        when(resourceRepository.findByResourceTypeAndActiveTrue(ResourceType.HTTP))
                .thenReturn(List.of(custom, typeDefault));
        when(resourceRepository.findByActiveTrueAndCheckIntervalSecondsNotNull()).thenReturn(List.of(custom));
        when(httpCheckService.check(any())).thenReturn(null);

        checkExecutorService.dispatch();
        // A second pass right away must not re-run either resource: both intervals have not elapsed.
        checkExecutorService.dispatch();

        verify(httpCheckService, org.mockito.Mockito.timeout(2000).times(1)).check(custom);
        verify(httpCheckService, org.mockito.Mockito.timeout(2000).times(1)).check(typeDefault);
    }

    @Test
    void checksAreSkippedAndRecordedAsMaintenanceDuringAWindow() {
        MonitoredResource resource = MonitoredResource.builder().id(9L).name("db").target("http://db")
                .active(true).resourceType(ResourceType.HTTP).build();
        tech.wenisch.kairos.entity.MaintenanceWindow window = tech.wenisch.kairos.entity.MaintenanceWindow.builder()
                .name("upgrade").build();
        when(maintenanceWindowService.findActiveFor(resource)).thenReturn(Optional.of(window));
        when(configRepository.findByTypeName("HTTP")).thenReturn(Optional.empty());

        assertThat(checkExecutorService.runImmediateCheck(resource)).isTrue();

        verify(maintenanceWindowService, org.mockito.Mockito.timeout(2000)).recordMaintenanceCheck(resource, window);
        verify(httpCheckService, never()).check(any());
    }

    private CheckExecutorService executorWith(ClusterCoordinator coordinator, ClusterLock lock) {
        return new CheckExecutorService(httpCheckService, dockerCheckService, tcpCheckService, pingCheckService,
                dnsCheckService, heartbeatService, dockerRepositorySyncService, openshiftRouteSyncService,
                liteLlmSyncService, kubernetesIngressSyncService, kubernetesServiceSyncService,
                resourceStatusStreamService, resourceRepository, configRepository, resourceDiscoveryRepository,
                discoveryConfigRepository, checkAuditService, maintenanceWindowService, coordinator, lock);
    }

    @Test
    void aFollowerDoesNotDispatchAnyWork() {
        ClusterCoordinator follower = org.mockito.Mockito.mock(ClusterCoordinator.class);
        when(follower.isLeader()).thenReturn(false);
        CheckExecutorService executor = executorWith(follower, new tech.wenisch.kairos.ha.LocalClusterLock());

        executor.dispatch();
        executor.runChecksOnStartup();

        verifyNoInteractions(configRepository, resourceRepository, discoveryConfigRepository, resourceDiscoveryRepository);
        executor.shutdown();
    }

    @Test
    void aNewLeaderStartsDispatchingRightAway() {
        ClusterCoordinator leader = org.mockito.Mockito.mock(ClusterCoordinator.class);
        when(leader.isLeader()).thenReturn(true);
        when(configRepository.findByTypeName(any())).thenReturn(Optional.empty());
        when(discoveryConfigRepository.findByTypeName(any())).thenReturn(Optional.empty());
        CheckExecutorService executor = executorWith(leader, new tech.wenisch.kairos.ha.LocalClusterLock());

        executor.onLeaderChanged(new LeaderChangedEvent(true));
        verify(configRepository, org.mockito.Mockito.atLeastOnce()).findByTypeName(any());

        org.mockito.Mockito.clearInvocations(configRepository);
        executor.onLeaderChanged(new LeaderChangedEvent(false));
        verifyNoInteractions(configRepository);
        executor.shutdown();
    }

    @Test
    void aCheckAlreadyRunningOnAnotherReplicaIsSkipped() {
        MonitoredResource resource = MonitoredResource.builder().id(8L).name("api").active(true)
                .resourceType(ResourceType.HTTP).build();
        ClusterLock heldElsewhere = org.mockito.Mockito.mock(ClusterLock.class);
        when(heldElsewhere.tryAcquire(eq("check:8"), any())).thenReturn(Optional.empty());
        when(configRepository.findByTypeName("HTTP")).thenReturn(Optional.empty());
        CheckExecutorService executor = executorWith(new LocalClusterCoordinator(), heldElsewhere);

        assertThat(executor.runImmediateCheck(resource, "admin")).isTrue();

        verify(heldElsewhere, org.mockito.Mockito.timeout(1000)).tryAcquire(eq("check:8"), any());
        verifyNoInteractions(httpCheckService);
        executor.shutdown();
    }
}
