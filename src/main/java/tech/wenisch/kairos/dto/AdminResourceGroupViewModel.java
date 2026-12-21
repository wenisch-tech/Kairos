package tech.wenisch.kairos.dto;

import lombok.Builder;
import lombok.Data;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceDiscovery;
import tech.wenisch.kairos.entity.ResourceGroup;

import java.util.List;

@Data
@Builder
public class AdminResourceGroupViewModel {
    private Long groupId;
    private String groupName;
    private boolean ungrouped;
    private List<MonitoredResource> resources;
    private ResourceDiscovery resourceDiscovery;
    /** The group itself; null for the "Ungrouped" bucket. */
    private ResourceGroup group;
    /** Nesting level of the group (0 = top level). */
    private int depth;
    /** Full path, e.g. {@code Production / EU}; equals the name for top-level groups. */
    private String path;
    /** Comma separated ids of all groups below this one; the edit dialog must not offer them as parent. */
    private String descendantIds;
}
