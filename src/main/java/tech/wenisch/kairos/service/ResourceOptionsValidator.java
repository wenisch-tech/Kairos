package tech.wenisch.kairos.service;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import tech.wenisch.kairos.entity.ResourceType;

/** Validation of the per-resource options, shared by the admin form and the REST API. */
public final class ResourceOptionsValidator {

    private ResourceOptionsValidator() {
    }

    /** Raw option values as submitted. Null means "not set". */
    public record Options(
            ResourceType type,
            Integer checkIntervalSeconds,
            Integer timeoutSeconds,
            Integer outageThreshold,
            Integer recoveryThreshold,
            Integer heartbeatIntervalSeconds,
            Integer heartbeatGraceSeconds,
            String expectedStatusCodes,
            String bodyKeyword,
            boolean bodyKeywordRegex,
            String requestHeaders) {
    }

    /** Returns a message for the first problem, or null when everything is acceptable. */
    public static String validate(Options o) {
        if (o.checkIntervalSeconds() != null && o.checkIntervalSeconds() < CheckExecutorService.MIN_RESOURCE_INTERVAL_SECONDS) {
            return "Check interval must be at least " + CheckExecutorService.MIN_RESOURCE_INTERVAL_SECONDS
                    + " seconds, or empty to use the type default.";
        }
        if (o.timeoutSeconds() != null && (o.timeoutSeconds() < 1 || o.timeoutSeconds() > 300)) {
            return "Timeout must be between 1 and 300 seconds, or empty for the default.";
        }
        if (isOutOfRange(o.outageThreshold()) || isOutOfRange(o.recoveryThreshold())) {
            return "Failure and recovery thresholds must be between 1 and 100, or empty for the type default.";
        }
        if ((o.heartbeatIntervalSeconds() != null && o.heartbeatIntervalSeconds() < 1)
                || (o.heartbeatGraceSeconds() != null && o.heartbeatGraceSeconds() < 0)) {
            return "Heartbeat interval must be at least 1 second and grace cannot be negative.";
        }
        if (o.type() == ResourceType.HTTP) {
            if (!HttpAssertions.isValidStatusSpec(o.expectedStatusCodes())) {
                return "Expected status codes must be codes or ranges between 100 and 599, e.g. 200-299,301.";
            }
            if (o.bodyKeywordRegex() && o.bodyKeyword() != null && !o.bodyKeyword().isBlank()) {
                try {
                    Pattern.compile(o.bodyKeyword());
                } catch (PatternSyntaxException ex) {
                    return "Invalid keyword regular expression: " + ex.getDescription();
                }
            }
            String badHeader = HttpAssertions.firstInvalidHeaderLine(o.requestHeaders());
            if (badHeader != null) {
                return "Request header not accepted: \"" + abbreviate(badHeader)
                        + "\". Use one \"Name: value\" per line; Host, Content-Length, Connection, Expect and Upgrade are managed by Kairos.";
            }
        }
        return null;
    }

    private static boolean isOutOfRange(Integer threshold) {
        return threshold != null && (threshold < 1 || threshold > 100);
    }

    private static String abbreviate(String value) {
        return value.length() <= 60 ? value : value.substring(0, 60) + "...";
    }
}
