package tech.wenisch.kairos.service;

import org.junit.jupiter.api.Test;
import tech.wenisch.kairos.entity.MonitoredResource;

import static org.assertj.core.api.Assertions.assertThat;

class HttpAssertionsTest {

    @Test
    void defaultsKeepPreviousBehaviour() {
        MonitoredResource resource = new MonitoredResource();
        assertThat(HttpAssertions.method(resource)).isEqualTo("GET");
        assertThat(HttpAssertions.statusAccepted(null, 200)).isTrue();
        assertThat(HttpAssertions.statusAccepted(null, 299)).isTrue();
        assertThat(HttpAssertions.statusAccepted(null, 301)).isFalse();
        assertThat(HttpAssertions.statusAccepted("  ", 500)).isFalse();
        assertThat(HttpAssertions.keywordSatisfied(resource, "anything")).isTrue();
    }

    @Test
    void statusSpecSupportsListsAndRanges() {
        assertThat(HttpAssertions.statusAccepted("200-299,301,404", 404)).isTrue();
        assertThat(HttpAssertions.statusAccepted("200-299,301,404", 301)).isTrue();
        assertThat(HttpAssertions.statusAccepted("200-299,301,404", 302)).isFalse();
        assertThat(HttpAssertions.statusAccepted("garbage", 200)).isTrue();
    }

    @Test
    void validatesStatusSpec() {
        assertThat(HttpAssertions.isValidStatusSpec("200-299,301")).isTrue();
        assertThat(HttpAssertions.isValidStatusSpec("")).isTrue();
        assertThat(HttpAssertions.isValidStatusSpec("99")).isFalse();
        assertThat(HttpAssertions.isValidStatusSpec("300-200")).isFalse();
        assertThat(HttpAssertions.isValidStatusSpec("200,abc")).isFalse();
    }

    @Test
    void keywordPlainRegexAndInverted() {
        MonitoredResource plain = MonitoredResource.builder().bodyKeyword("ok").build();
        assertThat(HttpAssertions.keywordSatisfied(plain, "all ok")).isTrue();
        assertThat(HttpAssertions.keywordSatisfied(plain, "failed")).isFalse();
        assertThat(HttpAssertions.keywordSatisfied(plain, null)).isFalse();

        MonitoredResource regex = MonitoredResource.builder().bodyKeyword("v\\d+").bodyKeywordRegex(true).build();
        assertThat(HttpAssertions.keywordSatisfied(regex, "build v42")).isTrue();
        assertThat(HttpAssertions.keywordSatisfied(regex, "build vX")).isFalse();

        MonitoredResource inverted = MonitoredResource.builder().bodyKeyword("error").invertKeyword(true).build();
        assertThat(HttpAssertions.keywordSatisfied(inverted, "fine")).isTrue();
        assertThat(HttpAssertions.keywordSatisfied(inverted, "an error")).isFalse();
        assertThat(HttpAssertions.keywordFailure(inverted)).contains("forbidden");
    }

    @Test
    void invalidRegexFailsInsteadOfThrowing() {
        MonitoredResource broken = MonitoredResource.builder().bodyKeyword("(").bodyKeywordRegex(true).build();
        assertThat(HttpAssertions.keywordSatisfied(broken, "(")).isFalse();
    }

    @Test
    void parsesHeadersAndSkipsRestrictedOnes() {
        var headers = HttpAssertions.headers("X-Token: abc\n\nbad line\nHost: evil\nAccept : text/plain\r\nContent-Length: 5");
        assertThat(headers).extracting(h -> h[0]).containsExactly("X-Token", "Accept");
        assertThat(headers.get(0)[1]).isEqualTo("abc");
    }

    @Test
    void unknownMethodFallsBackToGet() {
        assertThat(HttpAssertions.method(MonitoredResource.builder().httpMethod("post").build())).isEqualTo("POST");
        assertThat(HttpAssertions.method(MonitoredResource.builder().httpMethod("BREW").build())).isEqualTo("GET");
    }
}
