package tech.wenisch.kairos.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.List;

import org.junit.jupiter.api.Test;

import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.repository.CheckResultRepository;

class DnsAndPingCheckTest {

    private final DnsCheckService dns = new DnsCheckService(mock(CheckResultRepository.class),
            mock(ResourceStatusStreamService.class), mock(OutageService.class), mock(MetricsService.class),
            mock(ApplicationTimeService.class));
    private final PingCheckService ping = new PingCheckService(mock(CheckResultRepository.class),
            mock(ResourceStatusStreamService.class), mock(OutageService.class), mock(MetricsService.class),
            mock(ApplicationTimeService.class));

    @Test
    void ipLiteralResolvesToItselfAndMatchesExpectedValue() {
        var ok = dns.probe("127.0.0.1", "A", "127.0.0.1", 2000);
        assertThat(ok.status()).isEqualTo(CheckStatus.AVAILABLE);
        assertThat(ok.message()).contains("127.0.0.1");
    }

    @Test
    void missingExpectedAddressFails() {
        var result = dns.probe("127.0.0.1", "ANY", "10.9.9.9", 2000);
        assertThat(result.status()).isEqualTo(CheckStatus.NOT_AVAILABLE);
        assertThat(result.errorCode()).isEqualTo("UNEXPECTED_ANSWER");
        assertThat(result.message()).contains("10.9.9.9");
    }

    @Test
    void wrongRecordTypeFindsNoRecord() {
        var result = dns.probe("127.0.0.1", "AAAA", null, 2000);
        assertThat(result.status()).isEqualTo(CheckStatus.NOT_AVAILABLE);
        assertThat(result.errorCode()).isEqualTo("NO_RECORD");
    }

    @Test
    void unresolvableNameFails() {
        // .invalid is reserved and never resolves (RFC 6761).
        var result = dns.probe("kairos-test.invalid", "ANY", null, 5000);
        assertThat(result.status()).isNotEqualTo(CheckStatus.AVAILABLE);
    }

    @Test
    void blankTargetIsRejected() {
        assertThat(dns.probe("  ").errorCode()).isEqualTo("INVALID_TARGET");
        assertThat(ping.probe(null).errorCode()).isEqualTo("INVALID_TARGET");
    }

    @Test
    void expectedValuesAreComparedCanonically() {
        List<String> resolved = List.of("2001:db8:0:0:0:0:0:1", "10.0.0.1");
        assertThat(DnsCheckService.missingExpected("2001:DB8::1, 10.0.0.1", resolved)).isEmpty();
        assertThat(DnsCheckService.missingExpected("10.0.0.2 2001:db8::1", resolved)).containsExactly("10.0.0.2");
        assertThat(DnsCheckService.missingExpected(null, resolved)).isEmpty();
    }

    @Test
    void recordTypeFallsBackToAny() {
        assertThat(DnsCheckService.normalizeType("aaaa")).isEqualTo("AAAA");
        assertThat(DnsCheckService.normalizeType("MX")).isEqualTo("ANY");
        assertThat(DnsCheckService.normalizeType(null)).isEqualTo("ANY");
    }

    @Test
    void pingReachesLoopback() {
        // Works with ICMP or with the TCP fallback because a closed local port still answers.
        assertThat(ping.probe("127.0.0.1", 2000).status()).isEqualTo(CheckStatus.AVAILABLE);
    }
}
