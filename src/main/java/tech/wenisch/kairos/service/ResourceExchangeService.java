package tech.wenisch.kairos.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLFactory;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceGroup;
import tech.wenisch.kairos.entity.ResourceType;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ResourceExchangeService {

    private static final int EXCHANGE_SCHEMA_VERSION = 1;

    private final ResourceService resourceService;
    private final ApplicationTimeService applicationTimeService;

    public String exportResourcesAsYaml() throws IOException {
        List<MonitoredResource> resources = resourceService.findAll();

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", "kairos-resources");
        root.put("schemaVersion", EXCHANGE_SCHEMA_VERSION);
        root.put("exportedAt", applicationTimeService.now().toString());
        root.put("resourceCount", resources.size());
        root.put("resources", resources.stream().map(this::toResourceNode).collect(Collectors.toList()));

        return yamlMapper().writeValueAsString(root);
    }

    public ImportResult importResourcesFromYaml(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Please select a YAML file to import.");
        }

        JsonNode root = yamlMapper().readTree(file.getInputStream());
        JsonNode resourcesNode = extractResourcesNode(root);
        if (resourcesNode == null || !resourcesNode.isArray()) {
            throw new IllegalArgumentException("Invalid YAML format: expected a 'resources' array.");
        }

        Map<String, MonitoredResource> existingByKey = new LinkedHashMap<>();
        for (MonitoredResource existing : resourceService.findAll()) {
            existingByKey.put(resourceKey(existing.getResourceType(), existing.getTarget()), existing);
        }

        int imported = 0;
        int updated = 0;
        int skipped = 0;
        List<String> notes = new ArrayList<>();

        for (JsonNode node : resourcesNode) {
            String name = firstText(node, "name", "displayName", "title");
            String target = firstText(node, "target", "url", "endpoint", "image");
            String typeText = firstText(node, "resourceType", "type");

            if (target == null || target.isBlank() || typeText == null || typeText.isBlank()) {
                skipped++;
                continue;
            }

            ResourceType resourceType = parseResourceType(typeText).orElse(null);
            if (resourceType == null) {
                skipped++;
                notes.add("Skipped entry with unknown resource type: " + typeText);
                continue;
            }

            String key = resourceKey(resourceType, target);
            MonitoredResource resource = existingByKey.get(key);
            boolean isNew = resource == null;
            if (isNew) {
                resource = new MonitoredResource();
            }

            resource.setName((name == null || name.isBlank()) ? target.trim() : name.trim());
            resource.setResourceType(resourceType);
            resource.setTarget(target.trim());
            resource.setSkipTls(readBoolean(node, false, "skipTLS", "skipTls"));
            resource.setRecursive(readBoolean(node, false, "recursive"));
            resource.setActive(readBoolean(node, "active", true));
            resource.setOutageThreshold(readInt(node, "outageThreshold").orElse(null));
            resource.setRecoveryThreshold(readInt(node, "recoveryThreshold").orElse(null));
            resource.setCheckIntervalSeconds(readInt(node, "checkIntervalSeconds").orElse(null));
            resource.setTimeoutSeconds(readInt(node, "timeoutSeconds").orElse(null));
            resource.setDnsRecordType(firstText(node, "dnsRecordType"));
            resource.setDnsExpectedValue(firstText(node, "dnsExpectedValue"));
            String importedToken = firstText(node, "heartbeatToken");
            if (importedToken != null && !importedToken.isBlank()) {
                resource.setHeartbeatToken(importedToken.trim());
            }
            resource.setHeartbeatIntervalSeconds(readInt(node, "heartbeatIntervalSeconds").orElse(null));
            resource.setHeartbeatGraceSeconds(readInt(node, "heartbeatGraceSeconds").orElse(null));
            resource.setHttpMethod(firstText(node, "httpMethod"));
            resource.setExpectedStatusCodes(firstText(node, "expectedStatusCodes"));
            resource.setBodyKeyword(firstText(node, "bodyKeyword"));
            resource.setBodyKeywordRegex(readBoolean(node, false, "bodyKeywordRegex"));
            resource.setInvertKeyword(readBoolean(node, false, "invertKeyword"));
            resource.setRequestHeaders(firstText(node, "requestHeaders"));
            resource.setRequestBody(firstText(node, "requestBody"));
            resource.setFollowRedirects(readBoolean(node, true, "followRedirects"));
            resource.setDisplayOrder(readInt(node, "displayOrder", "order").orElse(0));

            String groupName = firstText(node, "groupName", "group");
            resource.getGroups().clear();
            List<String> groupPath = new java.util.ArrayList<>();
            if (node.path("groupPath").isArray()) {
                node.path("groupPath").forEach(segment -> groupPath.add(segment.asText("")));
            }
            ResourceGroup pathGroup = groupPath.isEmpty() ? null : resourceService.findOrCreateGroupByPath(groupPath);
            if (pathGroup != null) {
                // Nested groups: 'groupPath' lists the names from the top-level group down to the group itself.
                resource.getGroups().add(pathGroup);
            } else if (groupName != null && !groupName.isBlank()) {
                // Keep YAML compatibility simple by importing group names as plain labels when available.
                resource.getGroups().add(resourceService.findOrCreateGroupByName(groupName.trim()));
            }

            if (isNew) {
                readDateTime(node, "createdAt").ifPresent(resource::setCreatedAt);
            }

            MonitoredResource saved = resourceService.save(resource);
            existingByKey.put(resourceKey(saved.getResourceType(), saved.getTarget()), saved);

            if (isNew) {
                imported++;
            } else {
                updated++;
            }
        }

        return new ImportResult(imported, updated, skipped, notes);
    }

    private Map<String, Object> toResourceNode(MonitoredResource resource) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("name", resource.getName());
        node.put("resourceType", resource.getResourceType() != null ? resource.getResourceType().name() : null);
        node.put("target", resource.getTarget());
        node.put("skipTLS", resource.isSkipTls());
        node.put("recursive", resource.isRecursive());
        node.put("active", resource.isActive());
        if (resource.getOutageThreshold() != null) {
            node.put("outageThreshold", resource.getOutageThreshold());
        }
        if (resource.getRecoveryThreshold() != null) {
            node.put("recoveryThreshold", resource.getRecoveryThreshold());
        }
        if (resource.getCheckIntervalSeconds() != null) {
            node.put("checkIntervalSeconds", resource.getCheckIntervalSeconds());
        }
        if (resource.getTimeoutSeconds() != null) {
            node.put("timeoutSeconds", resource.getTimeoutSeconds());
        }
        putIfPresent(node, "dnsRecordType", resource.getDnsRecordType());
        putIfPresent(node, "dnsExpectedValue", resource.getDnsExpectedValue());
        // The token is a credential, but the export is admin-only and a re-import must keep the push URL working.
        putIfPresent(node, "heartbeatToken", resource.getHeartbeatToken());
        if (resource.getHeartbeatIntervalSeconds() != null) {
            node.put("heartbeatIntervalSeconds", resource.getHeartbeatIntervalSeconds());
        }
        if (resource.getHeartbeatGraceSeconds() != null) {
            node.put("heartbeatGraceSeconds", resource.getHeartbeatGraceSeconds());
        }
        if (resource.getResourceType() == ResourceType.HTTP) {
            putIfPresent(node, "httpMethod", resource.getHttpMethod());
            putIfPresent(node, "expectedStatusCodes", resource.getExpectedStatusCodes());
            putIfPresent(node, "bodyKeyword", resource.getBodyKeyword());
            if (resource.isBodyKeywordRegex()) {
                node.put("bodyKeywordRegex", true);
            }
            if (resource.isInvertKeyword()) {
                node.put("invertKeyword", true);
            }
            putIfPresent(node, "requestHeaders", resource.getRequestHeaders());
            putIfPresent(node, "requestBody", resource.getRequestBody());
            if (!resource.isFollowRedirects()) {
                node.put("followRedirects", false);
            }
        }
        node.put("displayOrder", resource.getDisplayOrder());
        node.put("groupName", resource.getGroups().isEmpty() ? null
                : resource.getGroups().iterator().next().getName());
        if (!resource.getGroups().isEmpty() && resource.getGroups().iterator().next().getParent() != null) {
            // Only written for nested groups, so files of flat setups stay unchanged.
            java.util.List<String> names = new java.util.ArrayList<>();
            ResourceGroup group = resource.getGroups().iterator().next();
            java.util.Set<Long> seen = new java.util.HashSet<>();
            for (ResourceGroup g = group; g != null && seen.add(g.getId()); g = g.getParent()) {
                names.add(0, g.getName());
            }
            node.put("groupPath", names);
        }
        node.put("createdAt", resource.getCreatedAt() != null ? resource.getCreatedAt().toString() : null);
        return node;
    }

    private static void putIfPresent(Map<String, Object> node, String key, String value) {
        if (value != null && !value.isBlank()) {
            node.put(key, value);
        }
    }

    private JsonNode extractResourcesNode(JsonNode root) {
        if (root == null) {
            return null;
        }
        if (root.isArray()) {
            return root;
        }
        return root.path("resources");
    }

    private String resourceKey(ResourceType resourceType, String target) {
        return (resourceType != null ? resourceType.name() : "") + "|" + (target == null ? "" : target.trim().toLowerCase(Locale.ROOT));
    }

    private Optional<ResourceType> parseResourceType(String type) {
        try {
            return Optional.of(ResourceType.valueOf(type.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private String firstText(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode candidate = node.path(name);
            if (!candidate.isMissingNode() && !candidate.isNull()) {
                String value = candidate.asText();
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    private boolean readBoolean(JsonNode node, String name, boolean defaultValue) {
        JsonNode candidate = node.path(name);
        if (candidate.isMissingNode() || candidate.isNull()) {
            return defaultValue;
        }
        return candidate.asBoolean(defaultValue);
    }

    private boolean readBoolean(JsonNode node, boolean defaultValue, String... names) {
        for (String name : names) {
            JsonNode candidate = node.path(name);
            if (!candidate.isMissingNode() && !candidate.isNull()) {
                return candidate.asBoolean(defaultValue);
            }
        }
        return defaultValue;
    }

    private Optional<LocalDateTime> readDateTime(JsonNode node, String name) {
        JsonNode candidate = node.path(name);
        if (candidate.isMissingNode() || candidate.isNull()) {
            return Optional.empty();
        }
        String value = candidate.asText();
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDateTime.parse(value));
        } catch (DateTimeParseException ex) {
            return Optional.empty();
        }
    }

    private Optional<Integer> readInt(JsonNode node, String... names) {
        for (String name : names) {
            JsonNode candidate = node.path(name);
            if (!candidate.isMissingNode() && !candidate.isNull()) {
                if (candidate.isInt() || candidate.isLong()) {
                    return Optional.of(candidate.asInt());
                }
                String value = candidate.asText();
                if (value != null && !value.isBlank()) {
                    try {
                        return Optional.of(Integer.parseInt(value.trim()));
                    } catch (NumberFormatException ignored) {
                        return Optional.empty();
                    }
                }
            }
        }
        return Optional.empty();
    }

    private ObjectMapper yamlMapper() {
        return new ObjectMapper(new YAMLFactory());
    }

    @Getter
    public static class ImportResult {
        private final int imported;
        private final int updated;
        private final int skipped;
        private final List<String> notes;

        public ImportResult(int imported, int updated, int skipped, List<String> notes) {
            this.imported = imported;
            this.updated = updated;
            this.skipped = skipped;
            this.notes = notes;
        }
    }
}
