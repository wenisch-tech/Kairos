package tech.wenisch.kairos.service;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides whether an instant-check target is covered by the configured domain rules.
 * <p>
 * Rules are compared with the parsed parts of the target (scheme, host, port, path), never with the raw
 * string: otherwise {@code *.example.com} would also accept {@code http://10.0.0.1/#.example.com}.
 * Targets that cannot be parsed unambiguously are rejected.
 */
final class TargetAllowList {

    private static final Pattern SCHEME = Pattern.compile("^([A-Za-z][A-Za-z0-9+.-]*)://");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]+");
    private static final Pattern PORT_OR_TAG = Pattern.compile("[A-Za-z0-9._-]*");
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f.]*:[0-9A-Fa-f.]*:[0-9A-Fa-f:.]*");
    private static final Pattern IMAGE_DIGEST = Pattern.compile("@[A-Za-z0-9]+:[0-9A-Fa-f]{32,}$");

    private TargetAllowList() {
    }

    static boolean allows(String target, List<String> rules) {
        if (rules.contains("*")) {
            return true;
        }
        Target parsed = parse(target);
        return parsed != null && rules.stream().anyMatch(rule -> matches(parsed, rule));
    }

    /** {@code authority} is the host including a port or image tag, if any. */
    private record Target(String scheme, String authority, String host, String path) {
    }

    private static Target parse(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (SCHEME.matcher(value).find()) {
            return parseUrl(value);
        }
        // host, host:port, image[:tag] or registry/repository
        int slash = value.indexOf('/');
        String authority = slash < 0 ? value : value.substring(0, slash);
        String path = slash < 0 ? "" : value.substring(slash);
        authority = IMAGE_DIGEST.matcher(authority).replaceFirst("");
        String host = hostOf(authority);
        return host == null ? null : new Target(null, authority, host, path);
    }

    private static Target parseUrl(String value) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null) {
            return null;
        }
        String path = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
        return new Target(uri.getScheme(), uri.getRawAuthority(), uri.getHost(), path);
    }

    private static String hostOf(String authority) {
        if (authority.startsWith("[")) {
            int end = authority.indexOf(']');
            if (end < 0) {
                return null;
            }
            String rest = authority.substring(end + 1);
            boolean validRest = rest.isEmpty() || (rest.startsWith(":") && PORT_OR_TAG.matcher(rest.substring(1)).matches());
            return validRest && IPV6.matcher(authority.substring(1, end)).matches() ? authority.substring(0, end + 1) : null;
        }
        int colon = authority.indexOf(':');
        if (colon != authority.lastIndexOf(':')) {
            return IPV6.matcher(authority).matches() ? authority : null;
        }
        String host = colon < 0 ? authority : authority.substring(0, colon);
        String portOrTag = colon < 0 ? "" : authority.substring(colon + 1);
        return NAME.matcher(host).matches() && PORT_OR_TAG.matcher(portOrTag).matches() ? host : null;
    }

    private static boolean matches(Target target, String rule) {
        String scheme = null;
        String rest = rule;
        Matcher schemeMatcher = SCHEME.matcher(rule);
        if (schemeMatcher.find()) {
            scheme = schemeMatcher.group(1);
            rest = rule.substring(schemeMatcher.end());
        }
        if (scheme != null && !scheme.equalsIgnoreCase(target.scheme())) {
            return false;
        }

        int slash = rest.indexOf('/');
        String authorityRule = (slash < 0 ? rest : rest.substring(0, slash)).toLowerCase(Locale.ROOT);
        // A rule without port covers every port; "host:port" (or "image:tag") has to match both.
        boolean authorityMatches = glob(authorityRule, target.host().toLowerCase(Locale.ROOT))
                || (authorityRule.contains(":") && glob(authorityRule, target.authority().toLowerCase(Locale.ROOT)));
        if (!authorityMatches) {
            return false;
        }

        if (slash < 0) {
            return true;
        }
        return !hasDotSegment(target.path()) && glob(rest.substring(slash), target.path());
    }

    /** "/public/../admin" must not pass a "/public/*" rule. */
    private static boolean hasDotSegment(String path) {
        for (String segment : path.split("[/\\\\]")) {
            String name = segment.split(";", 2)[0];
            if (".".equals(name) || "..".equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean glob(String rule, String value) {
        return value.matches(Pattern.quote(rule).replace("*", "\\E.*\\Q"));
    }
}
