package tech.wenisch.kairos.controller;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ApiRangeTest {

    @Test
    void explicitMinutesWinAndAreClamped() {
        assertThat(ApiController.resolveRangeMinutes(30, 24)).isEqualTo(30);
        assertThat(ApiController.resolveRangeMinutes(1, 24)).isEqualTo(5);
        assertThat(ApiController.resolveRangeMinutes(-10, 24)).isEqualTo(5);
        assertThat(ApiController.resolveRangeMinutes(Integer.MAX_VALUE, 24)).isEqualTo(90 * 24 * 60);
    }

    @Test
    void legacyHoursStillMapToThePresets() {
        assertThat(ApiController.resolveRangeMinutes(null, 24)).isEqualTo(1440);
        assertThat(ApiController.resolveRangeMinutes(null, 168)).isEqualTo(10080);
        assertThat(ApiController.resolveRangeMinutes(null, 720)).isEqualTo(43200);
        assertThat(ApiController.resolveRangeMinutes(null, 5)).isEqualTo(1440);
    }
}
