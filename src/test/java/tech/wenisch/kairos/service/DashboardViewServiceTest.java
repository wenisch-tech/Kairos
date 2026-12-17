package tech.wenisch.kairos.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class DashboardViewServiceTest {

    @Test
    void parseEnabledKeepsDisplayOrderAndDropsUnknownIds() {
        assertThat(DashboardViewService.parseEnabled("ledger, bogus ,timeline,LEDGER"))
                .containsExactly("timeline", "ledger");
    }

    @Test
    void parseEnabledFallsBackToAllViewsWhenNothingValid() {
        assertThat(DashboardViewService.parseEnabled(null)).containsExactlyElementsOf(DashboardViewService.allIds());
        assertThat(DashboardViewService.parseEnabled("nope")).containsExactlyElementsOf(DashboardViewService.allIds());
    }

    @Test
    void selectionStaysEmptyWhenNothingValidIsSubmitted() {
        assertThat(DashboardViewService.parseEnabledSelection(null)).isEmpty();
        assertThat(DashboardViewService.parseEnabledSelection(List.of("nope"))).isEmpty();
        assertThat(DashboardViewService.parseEnabledSelection(List.of("grouplog", "cards"))).containsExactly("cards", "grouplog");
    }

    @Test
    void defaultMustBeAutoOrEnabled() {
        List<String> enabled = List.of("cards", "recorder");
        assertThat(DashboardViewService.normalizeDefault("recorder", enabled)).isEqualTo("recorder");
        assertThat(DashboardViewService.normalizeDefault("ledger", enabled)).isEqualTo("auto");
        assertThat(DashboardViewService.normalizeDefault(null, enabled)).isEqualTo("auto");
        assertThat(DashboardViewService.normalizeDefault("AUTO", enabled)).isEqualTo("auto");
    }
}
