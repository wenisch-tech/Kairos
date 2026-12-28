package tech.wenisch.kairos.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceGroupVisibility;
import tech.wenisch.kairos.repository.ResourceGroupRepository;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ResourceGroupServiceTest {

    @Mock
    private ResourceGroupRepository resourceGroupRepository;

    private ResourceGroupService resourceGroupService;

    @BeforeEach
    void setUp() {
        resourceGroupService = new ResourceGroupService(resourceGroupRepository,
                org.mockito.Mockito.mock(tech.wenisch.kairos.repository.MonitoredResourceRepository.class));
    }

    @Test
    void findAllOrderedDelegatesToRepository() {
        ResourceGroup g = new ResourceGroup();
        g.setName("Infra");
        when(resourceGroupRepository.findAllByOrderByDisplayOrderAscNameAsc()).thenReturn(List.of(g));

        List<ResourceGroup> result = resourceGroupService.findAllOrdered();

        assertThat(result).containsExactly(g);
    }

    @Test
    void findByIdReturnsFromRepository() {
        ResourceGroup g = new ResourceGroup();
        g.setName("Apps");
        when(resourceGroupRepository.findById(1L)).thenReturn(Optional.of(g));

        Optional<ResourceGroup> result = resourceGroupService.findById(1L);

        assertThat(result).contains(g);
    }

    @Test
    void findByIdReturnsEmptyWhenNotFound() {
        when(resourceGroupRepository.findById(99L)).thenReturn(Optional.empty());

        Optional<ResourceGroup> result = resourceGroupService.findById(99L);

        assertThat(result).isEmpty();
    }

    @Test
    void saveTrimsGroupName() {
        ResourceGroup g = new ResourceGroup();
        g.setName("  Infra  ");
        when(resourceGroupRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ResourceGroup saved = resourceGroupService.save(g);

        assertThat(saved.getName()).isEqualTo("Infra");
    }

    @Test
    void saveWithNullNameDoesNotThrow() {
        ResourceGroup g = new ResourceGroup();
        g.setName(null);
        when(resourceGroupRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ResourceGroup saved = resourceGroupService.save(g);

        assertThat(saved.getName()).isNull();
    }

    @Test
    void deleteDelegatesToRepository() {
        resourceGroupService.delete(5L);

        verify(resourceGroupRepository).deleteById(5L);
    }

    // ── Nested groups ───────────────────────────────────────────────────────

    private static ResourceGroup group(long id, String name, ResourceGroup parent, ResourceGroupVisibility visibility) {
        return ResourceGroup.builder().id(id).name(name).parent(parent).visibility(visibility).build();
    }

    private static ResourceGroup group(long id, String name, ResourceGroup parent) {
        return group(id, name, parent, ResourceGroupVisibility.PUBLIC);
    }

    @Test
    void treeNestsSubgroupsAndBuildsPaths() {
        ResourceGroup prod = group(1, "Prod", null);
        ResourceGroup eu = group(2, "EU", prod);
        ResourceGroup db = group(3, "DB", eu);
        ResourceGroup staging = group(4, "Staging", null);
        when(resourceGroupRepository.findAllByOrderByDisplayOrderAscNameAsc())
                .thenReturn(List.of(prod, staging, eu, db));

        List<ResourceGroupService.GroupNode> flat = resourceGroupService.flatten();

        assertThat(flat).extracting(ResourceGroupService.GroupNode::id).containsExactly(1L, 2L, 3L, 4L);
        assertThat(flat).extracting(ResourceGroupService.GroupNode::depth).containsExactly(0, 1, 2, 0);
        assertThat(flat.get(2).path()).isEqualTo("Prod / EU / DB");
        assertThat(resourceGroupService.tree()).hasSize(2);
    }

    @Test
    void descendantIdsCoverTheWholeSubtreeButNotTheGroupItself() {
        ResourceGroup prod = group(1, "Prod", null);
        ResourceGroup eu = group(2, "EU", prod);
        ResourceGroup db = group(3, "DB", eu);
        ResourceGroup other = group(4, "Other", null);
        when(resourceGroupRepository.findAllByOrderByDisplayOrderAscNameAsc())
                .thenReturn(List.of(prod, eu, db, other));

        assertThat(resourceGroupService.descendantIds(1L)).containsExactlyInAnyOrder(2L, 3L);
        assertThat(resourceGroupService.withDescendantIds(2L)).containsExactlyInAnyOrder(2L, 3L);
        assertThat(resourceGroupService.descendantIds(4L)).isEmpty();
    }

    @Test
    void saveRejectsMakingAGroupItsOwnParent() {
        ResourceGroup g = group(1, "Prod", null);
        g.setParent(g);

        assertThatThrownBy(() -> resourceGroupService.save(g))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("own parent");
        verify(resourceGroupRepository, never()).save(any());
    }

    @Test
    void saveRejectsMovingAGroupBelowOneOfItsSubgroups() {
        ResourceGroup prod = group(1, "Prod", null);
        ResourceGroup eu = group(2, "EU", prod);
        prod.setParent(eu);

        assertThatThrownBy(() -> resourceGroupService.save(prod))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("subgroups");
    }

    @Test
    void saveAcceptsAValidParent() {
        ResourceGroup prod = group(1, "Prod", null);
        ResourceGroup eu = group(2, "EU", null);
        eu.setParent(prod);
        when(resourceGroupRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(resourceGroupService.save(eu).getParent()).isSameAs(prod);
    }

    @Test
    void effectiveVisibilityIsTheMostRestrictiveOnTheChain() {
        ResourceGroup hidden = group(1, "Internal", null, ResourceGroupVisibility.HIDDEN);
        ResourceGroup child = group(2, "Child", hidden, ResourceGroupVisibility.PUBLIC);
        ResourceGroup signedIn = group(3, "Team", null, ResourceGroupVisibility.AUTHENTICATED);
        ResourceGroup teamChild = group(4, "Sub", signedIn, ResourceGroupVisibility.PUBLIC);

        assertThat(resourceGroupService.effectiveVisibility(child)).isEqualTo(ResourceGroupVisibility.HIDDEN);
        assertThat(resourceGroupService.effectiveVisibility(teamChild)).isEqualTo(ResourceGroupVisibility.AUTHENTICATED);
        assertThat(resourceGroupService.isVisible(teamChild, false)).isFalse();
        assertThat(resourceGroupService.isVisible(teamChild, true)).isTrue();
        assertThat(resourceGroupService.isVisible(child, true)).isFalse();
    }

    @Test
    void resourceIsVisibleWhenAnyOfItsGroupsIsVisible() {
        ResourceGroup hidden = group(1, "Internal", null, ResourceGroupVisibility.HIDDEN);
        ResourceGroup hiddenChild = group(2, "Child", hidden);
        ResourceGroup open = group(3, "Open", null);

        MonitoredResource onlyHidden = MonitoredResource.builder().name("a").build();
        onlyHidden.getGroups().add(hiddenChild);
        MonitoredResource both = MonitoredResource.builder().name("b").build();
        both.getGroups().add(hiddenChild);
        both.getGroups().add(open);
        MonitoredResource ungrouped = MonitoredResource.builder().name("c").build();

        assertThat(resourceGroupService.isVisible(onlyHidden, true)).isFalse();
        assertThat(resourceGroupService.isVisible(both, false)).isTrue();
        assertThat(resourceGroupService.isVisible(ungrouped, false)).isTrue();
    }

    @Test
    void deleteMovesSubgroupsToTheParentOfTheDeletedGroup() {
        ResourceGroup prod = group(1, "Prod", null);
        ResourceGroup eu = group(2, "EU", prod);
        ResourceGroup db = group(3, "DB", eu);
        when(resourceGroupRepository.findById(2L)).thenReturn(Optional.of(eu));
        when(resourceGroupRepository.findByParent_Id(2L)).thenReturn(List.of(db));

        resourceGroupService.delete(2L);

        assertThat(db.getParent()).isSameAs(prod);
        verify(resourceGroupRepository).saveAll(List.of(db));
        verify(resourceGroupRepository).deleteById(2L);
    }

    @Test
    void deleteOfATopLevelGroupMakesItsSubgroupsTopLevel() {
        ResourceGroup prod = group(1, "Prod", null);
        ResourceGroup eu = group(2, "EU", prod);
        when(resourceGroupRepository.findById(1L)).thenReturn(Optional.of(prod));
        when(resourceGroupRepository.findByParent_Id(1L)).thenReturn(List.of(eu));

        resourceGroupService.delete(1L);

        assertThat(eu.getParent()).isNull();
    }

    @Test
    void selfAndAncestorIdsListTheChain() {
        ResourceGroup prod = group(1, "Prod", null);
        ResourceGroup eu = group(2, "EU", prod);

        assertThat(eu.getSelfAndAncestorIds()).containsExactly(2L, 1L);
        assertThat(eu.getPath()).isEqualTo("Prod / EU");
    }
}
