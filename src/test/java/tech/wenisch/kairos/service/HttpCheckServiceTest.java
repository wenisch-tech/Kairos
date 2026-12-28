package tech.wenisch.kairos.service;

import tech.wenisch.kairos.entity.CheckResult;
import tech.wenisch.kairos.entity.CheckStatus;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.CheckResultRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HttpCheckServiceTest {

    @Mock
    private CheckResultRepository checkResultRepository;

    @Mock
    private AuthService authService;

    @Mock
    private ResourceStatusStreamService resourceStatusStreamService;

    @Mock
    private OutageService outageService;

    @Mock
    private ProxySettingsService proxySettingsService;

    @Mock
    private TrustedCertificateService trustedCertificateService;

    @Mock
    private MetricsService metricsService;

    @Mock
    private ApplicationTimeService applicationTimeService;

    @Mock
    private CertificateInspectionService certificateInspectionService;

    @Mock
    private FaviconService faviconService;

    @InjectMocks
    private HttpCheckService httpCheckService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        lenient().when(applicationTimeService.now()).thenReturn(LocalDateTime.of(2026, 6, 19, 12, 0));
    }

    @Test
    void checkInvalidUrlReturnsNotAvailable() {
        MonitoredResource resource = MonitoredResource.builder()
                .id(1L)
                .name("Test")
                .resourceType(ResourceType.HTTP)
                .target("http://localhost:99999/nonexistent")
                .active(true)
                .build();

        when(checkResultRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        CheckResult result = httpCheckService.check(resource);
        assertThat(result.getStatus()).isEqualTo(CheckStatus.NOT_AVAILABLE);
        verify(metricsService).recordCheckResult(result);
        verify(outageService).evaluate(resource);
        verify(resourceStatusStreamService).publishResourceUpdate(resource);
    }

    @Test
    void getHttpClientUsesInsecureClientWhenSkipTlsIsEnabled() {
        String target = "https://example.com";

        assertThat(httpCheckService.getHttpClient(target, true))
                .isNotSameAs(httpCheckService.getHttpClient(target, false));
    }

    @Test
    void probeDoesNotFollowARedirectThatTheDomainRulesRefuse() throws Exception {
        java.util.List<String> requests = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(path);
            if ("/start".equals(path)) {
                exchange.getResponseHeaders().add("Location", "/internal");
                exchange.sendResponseHeaders(302, -1);
            } else {
                exchange.sendResponseHeaders(200, -1);
            }
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/start";

            assertThat(httpCheckService.probe(url, false, false, next -> false).status())
                    .isEqualTo(CheckStatus.NOT_AVAILABLE);
            assertThat(requests).containsExactly("/start");

            assertThat(httpCheckService.probe(url, false, false, next -> true).status())
                    .isEqualTo(CheckStatus.AVAILABLE);
            assertThat(requests).containsExactly("/start", "/start", "/internal");
        } finally {
            server.stop(0);
        }
    }
}
