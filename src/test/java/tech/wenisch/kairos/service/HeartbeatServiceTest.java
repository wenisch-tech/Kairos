package tech.wenisch.kairos.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;

class HeartbeatServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 17, 12, 0);

    private static MonitoredResource resource(LocalDateTime created, LocalDateTime last, Integer interval, Integer grace) {
        return MonitoredResource.builder().createdAt(created).lastHeartbeatAt(last)
                .heartbeatIntervalSeconds(interval).heartbeatGraceSeconds(grace).build();
    }

    @Test
    void recentHeartbeatIsAvailable() {
        var verdict = HeartbeatService.evaluate(resource(NOW.minusDays(1), NOW.minusSeconds(100), 60, 60), NOW);
        assertThat(verdict.status()).isEqualTo(CheckStatus.AVAILABLE);
    }

    @Test
    void heartbeatAtTheEdgeOfIntervalPlusGraceStillCounts() {
        assertThat(HeartbeatService.evaluate(resource(NOW.minusDays(1), NOW.minusSeconds(120), 60, 60), NOW).status())
                .isEqualTo(CheckStatus.AVAILABLE);
        assertThat(HeartbeatService.evaluate(resource(NOW.minusDays(1), NOW.minusSeconds(121), 60, 60), NOW).status())
                .isEqualTo(CheckStatus.NOT_AVAILABLE);
    }

    @Test
    void missedHeartbeatReportsAnErrorCode() {
        var verdict = HeartbeatService.evaluate(resource(NOW.minusDays(1), NOW.minusHours(2), 60, 0), NOW);
        assertThat(verdict.status()).isEqualTo(CheckStatus.NOT_AVAILABLE);
        assertThat(verdict.errorCode()).isEqualTo("HEARTBEAT_MISSED");
    }

    @Test
    void newResourceIsUnknownUntilItsFirstPeriodHasPassed() {
        assertThat(HeartbeatService.evaluate(resource(NOW.minusSeconds(30), null, 60, 60), NOW).status())
                .isEqualTo(CheckStatus.UNKNOWN);
        var late = HeartbeatService.evaluate(resource(NOW.minusSeconds(500), null, 60, 60), NOW);
        assertThat(late.status()).isEqualTo(CheckStatus.NOT_AVAILABLE);
        assertThat(late.message()).contains("since creation");
    }

    @Test
    void defaultsApplyWhenNothingIsConfigured() {
        // 300 s interval + 60 s grace by default.
        assertThat(HeartbeatService.evaluate(resource(NOW.minusDays(1), NOW.minusSeconds(360), null, null), NOW).status())
                .isEqualTo(CheckStatus.AVAILABLE);
        assertThat(HeartbeatService.evaluate(resource(NOW.minusDays(1), NOW.minusSeconds(361), null, null), NOW).status())
                .isEqualTo(CheckStatus.NOT_AVAILABLE);
    }

    @Test
    void tokensAreLongUrlSafeAndUnique() {
        String a = HeartbeatService.newToken();
        assertThat(a).hasSizeGreaterThanOrEqualTo(43).matches("[A-Za-z0-9_-]+");
        assertThat(HeartbeatService.newToken()).isNotEqualTo(a);
    }
}
