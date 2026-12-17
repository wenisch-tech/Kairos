package tech.wenisch.kairos.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

/** Which landing-page views exist, which of them a visitor may use, and which one opens first. */
@Service
@RequiredArgsConstructor
public class DashboardViewService {

    public static final String AUTO = "auto";

    /** A selectable landing-page view. */
    public record View(String id, String label, String icon, String description) {
    }

    /** All views in display order. Timeline and Cards are the original ones. */
    public static final List<View> ALL_VIEWS = List.of(
            new View("timeline", "Timeline", "chart-no-axes-column", "A status strip for every resource"),
            new View("recorder", "Recorder", "chart-line", "24 h response-time graph in six 4-hour windows"),
            new View("ledger", "Ledger", "history", "Status in words, how long, and recent outages"),
            new View("cards", "Cards", "layout-grid", "One tile per resource"),
            new View("grouplog", "Group", "network", "Per group: current states and an outage timeline"));

    /** What a given visitor sees: the offered views and the one to open first. */
    public record Resolved(List<View> available, String defaultView) {
    }

    private final ResourceTypeConfigRepository configRepository;

    public static Set<String> allIds() {
        Set<String> ids = new LinkedHashSet<>();
        ALL_VIEWS.forEach(view -> ids.add(view.id()));
        return ids;
    }

    /** Parses a stored comma list, dropping unknown ids; an empty result means "all views". */
    public static List<String> parseEnabled(String stored) {
        Set<String> known = allIds();
        Set<String> chosen = new LinkedHashSet<>();
        if (stored != null) {
            for (String part : stored.split(",")) {
                String id = part.trim().toLowerCase(Locale.ROOT);
                if (known.contains(id)) {
                    chosen.add(id);
                }
            }
        }
        // the stored order is the display order
        return chosen.isEmpty() ? new ArrayList<>(known) : new ArrayList<>(chosen);
    }

    /** Every view: the enabled ones first in their configured order, then the disabled ones. */
    public static List<View> orderedViews(List<String> enabled) {
        List<View> ordered = new ArrayList<>();
        for (String id : enabled) {
            ALL_VIEWS.stream().filter(view -> view.id().equals(id)).findFirst().ifPresent(ordered::add);
        }
        ALL_VIEWS.stream().filter(view -> !ordered.contains(view)).forEach(ordered::add);
        return ordered;
    }

    /** Like {@link #parseEnabled} but an empty or fully unknown selection stays empty (so callers can reject it). */
    public static List<String> parseEnabledSelection(List<String> submitted) {
        if (submitted == null || submitted.isEmpty()) {
            return List.of();
        }
        Set<String> known = allIds();
        Set<String> ordered = new LinkedHashSet<>();
        for (String value : submitted) {
            String id = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
            if (known.contains(id)) {
                ordered.add(id);
            }
        }
        return new ArrayList<>(ordered);
    }

    public static String normalizeDefault(String value, List<String> enabled) {
        String id = value == null ? AUTO : value.trim().toLowerCase(Locale.ROOT);
        if (AUTO.equals(id) || enabled.contains(id)) {
            return id;
        }
        return AUTO;
    }

    public ResourceTypeConfig config() {
        return configRepository.findAll().stream().findFirst().orElseGet(() -> ResourceTypeConfig.builder().build());
    }

    public List<String> enabledIds() {
        return parseEnabled(config().getDashboardEnabledViews());
    }

    public String configuredDefault() {
        ResourceTypeConfig config = config();
        return normalizeDefault(config.getDashboardDefaultView(), parseEnabled(config.getDashboardEnabledViews()));
    }

    /**
     * @param admin           admins always get every view so they can preview what others get
     * @param autoView        the view "auto" resolves to (computed from the group count by the caller)
     */
    public Resolved resolve(boolean admin, String autoView) {
        ResourceTypeConfig config = config();
        List<String> enabled = parseEnabled(config.getDashboardEnabledViews());
        List<View> available = admin ? orderedViews(enabled)
                : orderedViews(enabled).stream().filter(view -> enabled.contains(view.id())).toList();
        List<String> offered = available.stream().map(View::id).toList();

        String configured = normalizeDefault(config.getDashboardDefaultView(), enabled);
        String wanted = AUTO.equals(configured) ? autoView : configured;
        String initial = offered.contains(wanted) ? wanted : offered.get(0);
        return new Resolved(available, initial);
    }
}
