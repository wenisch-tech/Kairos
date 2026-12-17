package tech.wenisch.kairos.service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

/** Per resource type latency limit, and how the charts show it. */
@Service
@RequiredArgsConstructor
public class LatencyThresholdService {

    public static final String STYLE_LINE = "line";
    public static final String STYLE_BACKGROUND = "background";
    public static final String STYLE_NONE = "none";
    public static final Set<String> STYLES = Set.of(STYLE_LINE, STYLE_BACKGROUND, STYLE_NONE);
    public static final int MAX_THRESHOLD_MS = 600_000;

    private final ResourceTypeConfigRepository configRepository;

    /** Limits in milliseconds by resource type name; types without a limit are left out. */
    public Map<String, Integer> thresholds() {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (ResourceTypeConfig config : configRepository.findAll()) {
            if (config.getTypeName() != null && config.getLatencyThresholdMs() > 0) {
                result.put(config.getTypeName(), config.getLatencyThresholdMs());
            }
        }
        return result;
    }

    public String style() {
        return configRepository.findAll().stream().findFirst()
                .map(config -> normalizeStyle(config.getLatencyThresholdStyle()))
                .orElse(STYLE_LINE);
    }

    public static String normalizeStyle(String value) {
        String style = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return STYLES.contains(style) ? style : STYLE_LINE;
    }

    public static int sanitizeThreshold(int value) {
        return Math.max(0, Math.min(MAX_THRESHOLD_MS, value));
    }
}
