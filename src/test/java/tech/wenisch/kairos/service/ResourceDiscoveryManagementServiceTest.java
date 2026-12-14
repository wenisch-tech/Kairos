package tech.wenisch.kairos.service;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import tech.wenisch.kairos.entity.DiscoveryServiceType;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceDiscovery;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceDiscoveryRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;

@ExtendWith(MockitoExtension.class)
class ResourceDiscoveryManagementServiceTest {

    @Mock private ResourceDiscoveryRepository discoveryRepository;
    @Mock private ResourceGroupRepository resourceGroupRepository;
    @Mock private MonitoredResourceRepository resourceRepository;
    @Mock private ResourceService resourceService;
    @InjectMocks private ResourceDiscoveryManagementService service;

    @Test
    void deletingAnIngressDiscoveryRemovesItsResourcesButKeepsSharedOnes() {
        ResourceDiscovery ingress = discovery(1L, "cluster", DiscoveryServiceType.KUBERNETES_INGRESS);
        ResourceDiscovery routes = discovery(2L, "routes", DiscoveryServiceType.OPENSHIFT_ROUTE);
        ResourceGroup main = group(10L, "cluster");
        ResourceGroup namespace = group(11L, "cluster/shop");
        ResourceGroup other = group(20L, "routes");
        MonitoredResource own = resource(100L, main, namespace);
        MonitoredResource shared = resource(101L, main, namespace, other);

        when(discoveryRepository.findById(1L)).thenReturn(Optional.of(ingress));
        when(discoveryRepository.findAll()).thenReturn(List.of(ingress, routes));
        when(resourceGroupRepository.findByNameIgnoreCase("cluster")).thenReturn(Optional.of(main));
        when(resourceGroupRepository.findAll()).thenReturn(List.of(main, namespace, other));
        when(resourceRepository.findByGroups_IdAndResourceType(10L, ResourceType.HTTP))
                .thenReturn(List.of(own, shared));

        service.delete(1L);

        verify(resourceService).delete(100L);
        verify(resourceService, never()).delete(101L);
        verify(resourceRepository).save(shared);
        org.junit.jupiter.api.Assertions.assertEquals(Set.of(other), shared.getGroups());
        verify(resourceGroupRepository).delete(main);
        verify(resourceGroupRepository).delete(namespace);
        verify(resourceGroupRepository, never()).delete(other);
        verify(discoveryRepository).delete(ingress);
    }

    private static ResourceDiscovery discovery(Long id, String name, DiscoveryServiceType type) {
        return ResourceDiscovery.builder().id(id).name(name).type(type).build();
    }

    private static ResourceGroup group(Long id, String name) {
        return ResourceGroup.builder().id(id).name(name).build();
    }

    private static MonitoredResource resource(Long id, ResourceGroup... groups) {
        MonitoredResource resource = new MonitoredResource();
        resource.setId(id);
        resource.setGroups(new HashSet<>(List.of(groups)));
        return resource;
    }
}
