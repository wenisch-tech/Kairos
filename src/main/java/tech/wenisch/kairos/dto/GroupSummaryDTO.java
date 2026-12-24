package tech.wenisch.kairos.dto;

/** A group of a resource; {@code parentId} is {@code null} for top-level groups, {@code path} includes the ancestors. */
public record GroupSummaryDTO(Long id, String name, Long parentId, String path) {
    public GroupSummaryDTO(Long id, String name) {
        this(id, name, null, name);
    }
}
