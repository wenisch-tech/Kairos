package tech.wenisch.kairos.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;

import org.junit.jupiter.api.Test;

import tech.wenisch.kairos.entity.NotificationPolicy;

class QuietHoursTest {

    private static NotificationPolicy policy(boolean enabled, String start, String end) {
        return NotificationPolicy.builder().quietHoursEnabled(enabled)
                .quietStart(start == null ? null : LocalTime.parse(start))
                .quietEnd(end == null ? null : LocalTime.parse(end)).build();
    }

    @Test
    void daytimeRangeIsHalfOpen() {
        NotificationPolicy p = policy(true, "09:00", "17:00");
        assertThat(QuietHours.isQuiet(p, LocalTime.of(8, 59))).isFalse();
        assertThat(QuietHours.isQuiet(p, LocalTime.of(9, 0))).isTrue();
        assertThat(QuietHours.isQuiet(p, LocalTime.of(16, 59))).isTrue();
        assertThat(QuietHours.isQuiet(p, LocalTime.of(17, 0))).isFalse();
    }

    @Test
    void rangeMayCrossMidnight() {
        NotificationPolicy p = policy(true, "22:00", "07:00");
        assertThat(QuietHours.isQuiet(p, LocalTime.of(23, 30))).isTrue();
        assertThat(QuietHours.isQuiet(p, LocalTime.of(0, 0))).isTrue();
        assertThat(QuietHours.isQuiet(p, LocalTime.of(6, 59))).isTrue();
        assertThat(QuietHours.isQuiet(p, LocalTime.of(7, 0))).isFalse();
        assertThat(QuietHours.isQuiet(p, LocalTime.of(12, 0))).isFalse();
        assertThat(QuietHours.isQuiet(p, LocalTime.of(21, 59))).isFalse();
    }

    @Test
    void disabledIncompleteOrEmptyRangesAreNeverQuiet() {
        assertThat(QuietHours.isQuiet(policy(false, "22:00", "07:00"), LocalTime.of(23, 0))).isFalse();
        assertThat(QuietHours.isQuiet(policy(true, null, "07:00"), LocalTime.of(3, 0))).isFalse();
        assertThat(QuietHours.isQuiet(policy(true, "08:00", "08:00"), LocalTime.of(8, 0))).isFalse();
    }
}
