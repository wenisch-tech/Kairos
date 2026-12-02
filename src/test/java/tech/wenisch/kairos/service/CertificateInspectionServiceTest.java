package tech.wenisch.kairos.service;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceCertificate;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.repository.CheckResultRepository;
import tech.wenisch.kairos.repository.ResourceCertificateRepository;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CertificateInspectionServiceTest {

    private static final char[] PASSWORD = "changeit".toCharArray();

    @TempDir
    static Path dir;
    private static KeyStore shortLived;
    private static KeyStore longLived;

    private final AtomicReference<ResourceCertificate> stored = new AtomicReference<>();
    private final MonitoredResource resource = MonitoredResource.builder()
            .id(1L).name("Test").resourceType(ResourceType.HTTP).target("https://example.test").build();
    private ResourceCertificateRepository repository;
    private NotificationDispatchService dispatch;
    private ApplicationTimeService time;
    private CertificateInspectionService service;
    private HttpsServer server;

    @BeforeAll
    static void createKeyStores() throws Exception {
        shortLived = keyStore("short", 10);
        longLived = keyStore("long", 365);
    }

    @BeforeEach
    void setUp() {
        repository = mock(ResourceCertificateRepository.class);
        when(repository.findByResourceId(1L)).thenAnswer(inv -> Optional.ofNullable(stored.get()));
        when(repository.save(any())).thenAnswer(inv -> {
            stored.set(inv.getArgument(0));
            return inv.getArgument(0);
        });
        dispatch = mock(NotificationDispatchService.class);
        time = mock(ApplicationTimeService.class);
        when(time.now()).thenAnswer(inv -> LocalDateTime.now(ZoneOffset.UTC));
        service = new CertificateInspectionService(repository, dispatch, time);
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void recordsCertificateDetails() throws Exception {
        service.record(resource, "example.test", certificate(longLived), true, null);

        ResourceCertificate entry = stored.get();
        assertThat(entry.getSubject()).isEqualTo("CN=Kairos Test");
        assertThat(entry.getIssuer()).isEqualTo("CN=Kairos Test");
        assertThat(entry.getSubjectAltNames()).isEqualTo("example.test, 192.0.2.1");
        assertThat(entry.getKeyUsage()).isEqualTo("TLS server authentication");
        assertThat(entry.getPublicKey()).isEqualTo("RSA 2048");
        assertThat(entry.getSha256()).hasSize(95);
        assertThat(entry.getVerified()).isTrue();
        assertThat(service.daysRemaining(entry)).isBetween(363L, 365L);
        assertThat(service.expiryStage(entry)).isEqualTo(ResourceCertificate.ExpiryStage.NONE);
        verify(dispatch, times(0)).dispatchCertificateExpiry(any(), any());
    }

    @Test
    void notifiesOncePerCertificateAndStage() throws Exception {
        X509Certificate expiring = certificate(shortLived);
        service.record(resource, "example.test", expiring, true, null);
        service.record(resource, "example.test", expiring, true, null);
        verify(dispatch, times(1)).dispatchCertificateExpiry(any(), any());

        when(time.now()).thenAnswer(inv -> LocalDateTime.now(ZoneOffset.UTC).plusDays(20));
        service.record(resource, "example.test", expiring, false, "expired");
        service.record(resource, "example.test", expiring, false, "expired");
        verify(dispatch, times(2)).dispatchCertificateExpiry(any(), any());
        assertThat(stored.get().getNotifiedStage()).isEqualTo(ResourceCertificate.ExpiryStage.EXPIRED);

        when(time.now()).thenAnswer(inv -> LocalDateTime.now(ZoneOffset.UTC));
        service.record(resource, "example.test", certificate(longLived), true, null);
        assertThat(stored.get().getNotifiedStage()).isEqualTo(ResourceCertificate.ExpiryStage.NONE);
    }

    @Test
    void httpCheckReadsCertificateRejectedForTrustAndHostname() throws Exception {
        // Self-signed and issued for example.test, but served on 127.0.0.1.
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(longLived, PASSWORD);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        AtomicReference<String> inspectionAuthorization = new AtomicReference<>();
        server.createContext("/", exchange -> {
            inspectionAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        MonitoredResource target = MonitoredResource.builder()
                .id(1L).name("Test").resourceType(ResourceType.HTTP)
                .target("https://127.0.0.1:" + server.getAddress().getPort() + "/").build();

        CheckResultRepository results = mock(CheckResultRepository.class);
        when(results.save(any())).thenAnswer(inv -> inv.getArgument(0));
        HttpCheckService httpCheckService = new HttpCheckService(results, mock(AuthService.class),
                mock(ResourceStatusStreamService.class), mock(OutageService.class), mock(ProxySettingsService.class),
                mock(TrustedCertificateService.class), mock(MetricsService.class), time, service,
                mock(FaviconService.class));

        assertThat(httpCheckService.check(target).getMessage()).contains("SSLHandshakeException");
        assertThat(stored.get()).isNotNull();
        assertThat(stored.get().getVerified()).isFalse();
        assertThat(stored.get().getVerificationError()).isNotBlank();
        assertThat(stored.get().getSubject()).isEqualTo("CN=Kairos Test");
        assertThat(inspectionAuthorization.get()).isNull();
    }

    @Test
    void webhookBodyContainsEscapedCertificateValues() {
        when(time.formatIsoUtc(any())).thenReturn("2026-01-01T00:00:00Z");
        WebhookNotificationService webhook = new WebhookNotificationService(
                time, mock(NotificationHttpClientFactory.class), new ObjectMapper());
        ResourceCertificate entry = ResourceCertificate.builder()
                .issuer("O=\"Quoted\"")
                .notAfter(LocalDateTime.of(2026, 1, 1, 0, 0))
                .notifiedStage(ResourceCertificate.ExpiryStage.EXPIRED)
                .build();

        assertThat(webhook.buildCertificateBody(null, resource, entry))
                .contains("\"event\":\"CERTIFICATE_EXPIRED\"")
                .contains("O=\\\"Quoted\\\"");
        assertThat(webhook.buildCertificateBody("{{event_type}}|{{certificate_expires}}|{{certificate_issuer}}", resource, entry))
                .isEqualTo("CERTIFICATE_EXPIRED|2026-01-01T00:00:00Z|O=\\\"Quoted\\\"");
    }

    private static X509Certificate certificate(KeyStore keyStore) throws Exception {
        return (X509Certificate) keyStore.getCertificate("t");
    }

    private static KeyStore keyStore(String name, int validityDays) throws Exception {
        Path file = dir.resolve(name + ".p12");
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=Kairos Test",
                "-validity", String.valueOf(validityDays), "-storetype", "PKCS12", "-keystore", file.toString(),
                "-storepass", "changeit", "-ext", "san=dns:example.test,ip:192.0.2.1", "-ext", "eku=serverAuth")
                .inheritIO().start();
        assertThat(process.waitFor()).isZero();
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            keyStore.load(in, PASSWORD);
        }
        return keyStore;
    }
}
