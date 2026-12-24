package tech.wenisch.kairos.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResourceGroup {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(nullable = false)
    @Builder.Default
    private int displayOrder = 0;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    @Builder.Default
    private ResourceGroupVisibility visibility = ResourceGroupVisibility.PUBLIC;

    /** Parent group; {@code null} for a top-level group. */
    @ManyToOne
    @JoinColumn(name = "parent_id")
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private ResourceGroup parent;

    /** Ids of this group and all of its ancestors; a resource in this group is indirectly in each of them. */
    public java.util.Set<Long> getSelfAndAncestorIds() {
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>();
        ResourceGroup current = this;
        while (current != null && ids.add(current.getId())) {
            current = current.getParent();
        }
        return ids;
    }

    /** Full path including all ancestors, e.g. {@code Production / EU / Databases}. */
    public String getPath() {
        StringBuilder path = new StringBuilder(name == null ? "" : name);
        java.util.Set<Long> seen = new java.util.HashSet<>();
        ResourceGroup current = parent;
        while (current != null && seen.add(current.getId())) {
            path.insert(0, (current.getName() == null ? "" : current.getName()) + " / ");
            current = current.getParent();
        }
        return path.toString();
    }

    public ResourceGroupVisibility getVisibilityOrDefault() {
        return visibility == null ? ResourceGroupVisibility.PUBLIC : visibility;
    }
}
