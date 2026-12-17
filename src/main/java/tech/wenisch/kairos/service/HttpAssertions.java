package tech.wenisch.kairos.service;

import tech.wenisch.kairos.entity.MonitoredResource;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Request options and response assertions of an HTTP resource. Pure functions, no I/O. */
public final class HttpAssertions {

    static final String DEFAULT_STATUS_CODES = "200-299";
    private static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    /** Headers the JDK client manages itself and rejects. */
    private static final Set<String> RESTRICTED_HEADERS =
            Set.of("connection", "content-length", "expect", "host", "upgrade");

    private HttpAssertions() {
    }

    /** Upper-cased, validated method; GET when unset or unknown. */
    static String method(MonitoredResource resource) {
        String method = resource.getHttpMethod();
        if (method == null || method.isBlank()) {
            return "GET";
        }
        String normalized = method.trim().toUpperCase(Locale.ROOT);
        return METHODS.contains(normalized) ? normalized : "GET";
    }

    /** RFC 9110 token characters. */
    private static final Pattern HEADER_NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");

    /** Headers as name/value pairs. Blank, malformed and JDK-restricted lines are skipped. */
    static List<String[]> headers(String raw) {
        List<String[]> headers = new ArrayList<>();
        if (raw == null) {
            return headers;
        }
        for (String line : raw.split("\\R")) {
            String[] header = parseHeader(line);
            if (header != null) {
                headers.add(header);
            }
        }
        return headers;
    }

    /** The first non-blank line that {@link #headers} would drop, or null. */
    public static String firstInvalidHeaderLine(String raw) {
        if (raw == null) {
            return null;
        }
        for (String line : raw.split("\\R")) {
            if (!line.isBlank() && parseHeader(line) == null) {
                return line.trim();
            }
        }
        return null;
    }

    private static String[] parseHeader(String line) {
        int colon = line.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String name = line.substring(0, colon).trim();
        String value = line.substring(colon + 1).trim();
        if (!HEADER_NAME.matcher(name).matches() || RESTRICTED_HEADERS.contains(name.toLowerCase(Locale.ROOT))
                || value.chars().anyMatch(c -> c < 0x20 && c != '\t' || c == 0x7f)) {
            return null;
        }
        return new String[]{name, value};
    }

    /**
     * Whether {@code status} is accepted by a spec such as "200-299,301,404". Invalid parts are
     * ignored; a spec with no valid part falls back to 200-299.
     */
    static boolean statusAccepted(String spec, int status) {
        String effective = spec == null || spec.isBlank() ? DEFAULT_STATUS_CODES : spec;
        boolean anyValid = false;
        for (String part : effective.split(",")) {
            int[] range = parseRange(part.trim());
            if (range == null) {
                continue;
            }
            anyValid = true;
            if (status >= range[0] && status <= range[1]) {
                return true;
            }
        }
        return !anyValid && statusAccepted(DEFAULT_STATUS_CODES, status);
    }

    /** True when {@code spec} is blank or made only of valid codes and ranges. */
    public static boolean isValidStatusSpec(String spec) {
        if (spec == null || spec.isBlank()) {
            return true;
        }
        for (String part : spec.split(",")) {
            if (parseRange(part.trim()) == null) {
                return false;
            }
        }
        return true;
    }

    private static int[] parseRange(String part) {
        try {
            int dash = part.indexOf('-');
            int from = Integer.parseInt(dash < 0 ? part : part.substring(0, dash).trim());
            int to = dash < 0 ? from : Integer.parseInt(part.substring(dash + 1).trim());
            return from >= 100 && to <= 599 && from <= to ? new int[]{from, to} : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static boolean hasKeyword(MonitoredResource resource) {
        return resource.getBodyKeyword() != null && !resource.getBodyKeyword().isBlank();
    }

    /** True when the keyword rule passes. Always true when no keyword is configured. */
    static boolean keywordSatisfied(MonitoredResource resource, String body) {
        if (!hasKeyword(resource)) {
            return true;
        }
        String text = body == null ? "" : body;
        boolean found;
        if (resource.isBodyKeywordRegex()) {
            try {
                found = Pattern.compile(resource.getBodyKeyword()).matcher(text).find();
            } catch (PatternSyntaxException ex) {
                return false;
            }
        } else {
            found = text.contains(resource.getBodyKeyword());
        }
        return found != resource.isInvertKeyword();
    }

    /** Human readable reason for a failed keyword rule. */
    static String keywordFailure(MonitoredResource resource) {
        String shown = resource.getBodyKeyword();
        if (shown.length() > 80) {
            shown = shown.substring(0, 80) + "...";
        }
        return resource.isInvertKeyword()
                ? "Response body contains forbidden " + (resource.isBodyKeywordRegex() ? "pattern" : "keyword") + " '" + shown + "'"
                : "Response body does not contain " + (resource.isBodyKeywordRegex() ? "pattern" : "keyword") + " '" + shown + "'";
    }
}
