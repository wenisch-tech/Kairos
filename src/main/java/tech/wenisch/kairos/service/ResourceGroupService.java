package tech.wenisch.kairos.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceGroupVisibility;
import tech.wenisch.kairos.repository.MonitoredResourceRepository;
import tech.wenisch.kairos.repository.ResourceGroupRepository;

import org.springframework.transaction.annotation.Transactional;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Manages resource groups, including their hierarchy. A group may have a parent group; a resource
 * is directly a member of its groups and indirectly of every ancestor of those groups.
 */
@Service
@RequiredArgsConstructor
public class ResourceGroupService {

    /** Separator used in human readable group paths, e.g. {@code Production / EU / Databases}. */
    public static final String PATH_SEPARATOR = " / ";

    private final ResourceGroupRepository resourceGroupRepository;
    private final MonitoredResourceRepository resourceRepository;

    /** A group together with its position in the hierarchy. */
    public record GroupNode(ResourceGroup group, int depth, String path, List<GroupNode> children) {
        public Long id() {
            return group.getId();
        }
    }

    public List<ResourceGroup> findAllOrdered() {
        return resourceGroupRepository.findAllByOrderByDisplayOrderAscNameAsc();
    }

    /** All groups depth-first (parents before their subgroups); use for pickers together with {@link ResourceGroup#getPath()}. */
    public List<ResourceGroup> findAllHierarchical() {
        return flatten().stream().map(GroupNode::group).toList();
    }

    public Optional<ResourceGroup> findById(Long id) {
        return resourceGroupRepository.findById(id);
    }

    public ResourceGroup save(ResourceGroup resourceGroup) {
        if (resourceGroup.getName() != null) {
            resourceGroup.setName(resourceGroup.getName().trim());
        }
        if (resourceGroup.getVisibility() == null) {
            resourceGroup.setVisibility(ResourceGroupVisibility.PUBLIC);
        }
        validateParent(resourceGroup);
        return resourceGroupRepository.save(resourceGroup);
    }

    /**
     * Deletes a group. Its subgroups are not deleted: they move up to the parent of the deleted group
     * (or become top-level groups).
     */
    public void delete(Long id) {
        Optional<ResourceGroup> group = resourceGroupRepository.findById(id);
        ResourceGroup newParent = group.map(ResourceGroup::getParent).orElse(null);
        List<ResourceGroup> children = resourceGroupRepository.findByParent_Id(id);
        if (children != null && !children.isEmpty()) {
            children.forEach(child -> child.setParent(newParent));
            resourceGroupRepository.saveAll(children);
            resourceGroupRepository.flush();
        }
        resourceGroupRepository.deleteById(id);
    }

    // ── Hierarchy ───────────────────────────────────────────────────────────

    /** The group hierarchy: top-level groups, each with its subgroups, ordered by display order and name. */
    public List<GroupNode> tree() {
        List<ResourceGroup> all = findAllOrdered();
        Map<Long, List<ResourceGroup>> byParent = childrenByParentId(all);
        Set<Long> allIds = new HashSet<>();
        all.forEach(g -> allIds.add(g.getId()));

        List<GroupNode> roots = new ArrayList<>();
        for (ResourceGroup group : all) {
            Long parentId = parentId(group);
            // A group whose parent does not exist (anymore) is treated as top-level.
            if (parentId == null || !allIds.contains(parentId)) {
                roots.add(buildNode(group, 0, null, byParent, new HashSet<>()));
            }
        }
        return roots;
    }

    /** All groups depth-first (parents before their subgroups), each annotated with depth and path. */
    public List<GroupNode> flatten() {
        List<GroupNode> result = new ArrayList<>();
        Deque<GroupNode> stack = new ArrayDeque<>();
        List<GroupNode> roots = tree();
        for (int i = roots.size() - 1; i >= 0; i--) {
            stack.push(roots.get(i));
        }
        while (!stack.isEmpty()) {
            GroupNode node = stack.pop();
            result.add(node);
            for (int i = node.children().size() - 1; i >= 0; i--) {
                stack.push(node.children().get(i));
            }
        }
        return result;
    }

    /** Group id -> path label ({@code Production / EU}), for pickers and breadcrumbs. */
    public Map<Long, String> pathsById() {
        Map<Long, String> paths = new LinkedHashMap<>();
        flatten().forEach(node -> paths.put(node.id(), node.path()));
        return paths;
    }

    /** Ids of all groups below the given group (excluding the group itself). */
    public Set<Long> descendantIds(Long groupId) {
        if (groupId == null) {
            return Set.of();
        }
        Map<Long, List<ResourceGroup>> byParent = childrenByParentId(findAllOrdered());
        Set<Long> result = new LinkedHashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        queue.add(groupId);
        while (!queue.isEmpty()) {
            for (ResourceGroup child : byParent.getOrDefault(queue.poll(), List.of())) {
                if (!Objects.equals(child.getId(), groupId) && result.add(child.getId())) {
                    queue.add(child.getId());
                }
            }
        }
        return result;
    }

    /** The given group plus all groups below it. */
    public Set<Long> withDescendantIds(Long groupId) {
        if (groupId == null) {
            return Set.of();
        }
        Set<Long> result = new LinkedHashSet<>();
        result.add(groupId);
        result.addAll(descendantIds(groupId));
        return result;
    }

    /** Direct subgroups of a group, ordered. */
    public List<ResourceGroup> children(Long groupId) {
        return findAllOrdered().stream()
                .filter(g -> Objects.equals(parentId(g), groupId))
                .toList();
    }

    /** Ancestors of a group, root first, excluding the group itself. */
    public List<ResourceGroup> ancestors(ResourceGroup group) {
        List<ResourceGroup> chain = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        ResourceGroup current = group == null ? null : group.getParent();
        while (current != null && seen.add(current.getId())) {
            chain.add(current);
            current = current.getParent();
        }
        Collections.reverse(chain);
        return chain;
    }

    /** Human readable path of a group, e.g. {@code Production / EU / Databases}. */
    public String path(ResourceGroup group) {
        List<String> names = new ArrayList<>();
        ancestors(group).forEach(a -> names.add(a.getName()));
        names.add(group.getName());
        return String.join(PATH_SEPARATOR, names);
    }

    /**
     * Group ids a resource effectively belongs to: its direct groups plus every ancestor of those.
     */
    public Set<Long> effectiveGroupIds(MonitoredResource resource) {
        Set<Long> ids = new LinkedHashSet<>();
        for (ResourceGroup group : resource.getGroups()) {
            ids.add(group.getId());
            ancestors(group).forEach(a -> ids.add(a.getId()));
        }
        return ids;
    }

    // ── Visibility ──────────────────────────────────────────────────────────

    /** A subgroup is never more visible than its parent: the most restrictive visibility on the chain wins. */
    public ResourceGroupVisibility effectiveVisibility(ResourceGroup group) {
        ResourceGroupVisibility effective = group.getVisibilityOrDefault();
        for (ResourceGroup ancestor : ancestors(group)) {
            ResourceGroupVisibility candidate = ancestor.getVisibilityOrDefault();
            if (candidate.ordinal() > effective.ordinal()) {
                effective = candidate;
            }
        }
        return effective;
    }

    public boolean isVisible(ResourceGroup group, boolean authenticated) {
        return allows(effectiveVisibility(group), authenticated);
    }

    /**
     * A resource is visible when at least one of its groups is (most permissive group wins);
     * a resource without groups is always visible.
     */
    public boolean isVisible(MonitoredResource resource, boolean authenticated) {
        if (resource.getGroups().isEmpty()) {
            return true;
        }
        return resource.getGroups().stream().anyMatch(group -> isVisible(group, authenticated));
    }

    /**
     * Who may see the resource with this id. For callers outside a request, where the lazy group list of a
     * detached entity cannot be read. Unknown resources count as hidden.
     */
    @Transactional(readOnly = true)
    public ResourceGroupVisibility resourceVisibility(Long resourceId) {
        return resourceRepository.findById(resourceId)
                .map(resource -> {
                    if (isVisible(resource, false)) {
                        return ResourceGroupVisibility.PUBLIC;
                    }
                    return isVisible(resource, true)
                            ? ResourceGroupVisibility.AUTHENTICATED
                            : ResourceGroupVisibility.HIDDEN;
                })
                .orElse(ResourceGroupVisibility.HIDDEN);
    }

    private static boolean allows(ResourceGroupVisibility visibility, boolean authenticated) {
        return switch (visibility) {
            case PUBLIC -> true;
            case AUTHENTICATED -> authenticated;
            case HIDDEN -> false;
        };
    }

    // ── Internals ───────────────────────────────────────────────────────────

    private void validateParent(ResourceGroup group) {
        ResourceGroup parent = group.getParent();
        if (parent == null) {
            return;
        }
        if (group.getId() == null) {
            return; // a new group cannot be part of a cycle
        }
        Set<Long> seen = new HashSet<>();
        ResourceGroup current = parent;
        while (current != null) {
            if (Objects.equals(current.getId(), group.getId())) {
                throw new IllegalArgumentException(Objects.equals(parent.getId(), group.getId())
                        ? "A group cannot be its own parent."
                        : "A group cannot be moved below one of its own subgroups.");
            }
            if (!seen.add(current.getId())) {
                break;
            }
            current = current.getParent();
        }
    }

    private GroupNode buildNode(ResourceGroup group, int depth, String parentPath,
                                Map<Long, List<ResourceGroup>> byParent, Set<Long> path) {
        String label = parentPath == null ? group.getName() : parentPath + PATH_SEPARATOR + group.getName();
        List<GroupNode> children = new ArrayList<>();
        if (path.add(group.getId())) {
            for (ResourceGroup child : byParent.getOrDefault(group.getId(), List.of())) {
                if (!path.contains(child.getId())) {
                    children.add(buildNode(child, depth + 1, label, byParent, path));
                }
            }
            path.remove(group.getId());
        }
        return new GroupNode(group, depth, label, children);
    }

    private static Map<Long, List<ResourceGroup>> childrenByParentId(List<ResourceGroup> all) {
        Map<Long, List<ResourceGroup>> byParent = new LinkedHashMap<>();
        for (ResourceGroup group : all) {
            Long parentId = parentId(group);
            if (parentId != null) {
                byParent.computeIfAbsent(parentId, id -> new ArrayList<>()).add(group);
            }
        }
        return byParent;
    }

    private static Long parentId(ResourceGroup group) {
        return group.getParent() == null ? null : group.getParent().getId();
    }
}
