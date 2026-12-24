package tech.wenisch.kairos.dto;

import lombok.Data;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight shell used by the dashboard home page to pass group structure
 * without loading per-resource status data (status/timeline/uptime are
 * fetched client-side via the API).
 * <p>
 * Groups can be nested: {@link #children} holds the visible subgroups. {@link #resources} are the
 * resources directly in this group, {@link #allResources} additionally contains those of all
 * subgroups (each resource once).
 */
@Data
public class DashboardGroupShell {
    private ResourceGroup group;
    private List<MonitoredResource> resources;
    private List<DashboardGroupShell> children = new ArrayList<>();
    private List<MonitoredResource> allResources;
    /** Nesting level, 0 for top-level groups. */
    private int depth;
    /** Human readable path, e.g. {@code Production / EU}. */
    private String path;
    /** Comma separated ids of the group and its ancestors (root first); used by the live counters. */
    private String pathIds;

    public DashboardGroupShell(ResourceGroup group, List<MonitoredResource> resources) {
        this.group = group;
        this.resources = resources;
        this.allResources = resources;
        this.path = group == null ? null : group.getName();
        this.pathIds = group == null ? null : String.valueOf(group.getId());
    }

    public boolean isHasChildren() {
        return !children.isEmpty();
    }
}
