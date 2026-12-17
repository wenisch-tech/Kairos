package tech.wenisch.kairos.service;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceFavicon;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.entity.ResourceTypeAuth;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.ResourceFaviconRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FaviconServiceTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    private static final byte[] ICO = {0, 0, 1, 0, 1, 0};

    @TempDir
    static Path dir;
    private static SSLContext serverContext;
    private static SSLContext clientContext;

    private record Reply(int status, byte[] body, String location) {
    }

    private final Map<String, Reply> routes = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final Map<String, String> authorization = new ConcurrentHashMap<>();
    private final AtomicReference<ResourceFavicon> stored = new AtomicReference<>();
    private final AtomicReference<LocalDateTime> now = new AtomicReference<>(LocalDateTime.of(2026, 1, 1, 12, 0));
    private final ResourceTypeConfig config = ResourceTypeConfig.builder().build();
    private final Function<URI, HttpClient> clients = uri -> HttpClient.newBuilder().sslContext(clientContext).build();
    private FaviconService service;
    private HttpsServer server;
    private String base;

    @BeforeAll
    static void createTls() throws Exception {
        char[] password = "changeit".toCharArray();
        Path file = dir.resolve("server.p12");
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost",
                "-validity", "30", "-storetype", "PKCS12", "-keystore", file.toString(),
                "-storepass", "changeit", "-ext", "san=dns:localhost,ip:127.0.0.1")
                .inheritIO().start();
        assertThat(process.waitFor()).isZero();
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            keys.load(in, password);
        }
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keys, password);
        serverContext = SSLContext.getInstance("TLS");
        serverContext.init(keyManagers.getKeyManagers(), null, null);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null);
        trust.setCertificateEntry("t", keys.getCertificate("t"));
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trust);
        clientContext = SSLContext.getInstance("TLS");
        clientContext.init(null, trustManagers.getTrustManagers(), null);
    }

    @BeforeEach
    void setUp() throws IOException {
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext));
        server.createContext("/", exchange -> {
            String host = exchange.getRequestHeaders().getFirst("Host");
            String path = exchange.getRequestURI().getPath();
            requests.add(path);
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            if (header != null) {
                authorization.put(host.split(":")[0] + path, header);
            }
            Reply reply = routes.getOrDefault(path, new Reply(404, new byte[0], null));
            if (reply.location() != null) {
                exchange.getResponseHeaders().add("Location", reply.location());
            }
            exchange.sendResponseHeaders(reply.status(), reply.body().length == 0 ? -1 : reply.body().length);
            if (reply.body().length > 0) {
                exchange.getResponseBody().write(reply.body());
            }
            exchange.close();
        });
        server.start();
        base = "https://localhost:" + server.getAddress().getPort();

        ResourceFaviconRepository repository = mock(ResourceFaviconRepository.class);
        when(repository.findByResourceId(1L)).thenAnswer(inv -> Optional.ofNullable(stored.get()));
        when(repository.save(any())).thenAnswer(inv -> {
            stored.set(inv.getArgument(0));
            return inv.getArgument(0);
        });
        ResourceTypeConfigRepository configs = mock(ResourceTypeConfigRepository.class);
        when(configs.findAll()).thenReturn(List.of(config));
        AuthService authService = mock(AuthService.class);
        when(authService.findMatchingAuth(anyString(), anyString())).thenReturn(Optional.of(
                ResourceTypeAuth.builder().username("user").password("secret").build()));
        ApplicationTimeService time = mock(ApplicationTimeService.class);
        when(time.now()).thenAnswer(inv -> now.get());
        service = new FaviconService(repository, configs, authService, time);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        service.shutdown();
    }

    @Test
    void usesTheLinkedIconAndThrottlesToTheInterval() {
        page("<!-- <link rel='icon' href='/old.png'> --><LINK href='img/a.png?x=1&amp;y=2' rel='shortcut icon'>");
        route("/img/a.png", PNG);

        service.refresh(resource("/"), clients);
        assertThat(stored.get().getContent()).isEqualTo(PNG);
        assertThat(stored.get().getContentType()).isEqualTo("image/png");
        assertThat(requests).containsExactly("/", "/img/a.png");

        now.set(now.get().plusMinutes(59));
        service.refresh(resource("/"), clients);
        assertThat(requests).hasSize(2);

        now.set(now.get().plusMinutes(2));
        service.refresh(resource("/"), clients);
        assertThat(requests).hasSize(4);
    }

    @Test
    void fallsBackToFaviconIcoAndThrottlesMisses() {
        page("<html></html>");
        service.refresh(resource("/"), clients);
        service.refresh(resource("/"), clients);
        assertThat(stored.get().getContent()).isNull();
        assertThat(requests).containsExactly("/", "/favicon.ico");

        // A changed target is fetched immediately.
        route("/other", "<html></html>".getBytes(StandardCharsets.UTF_8));
        route("/favicon.ico", ICO);
        service.refresh(resource("/other"), clients);
        assertThat(stored.get().getContentType()).isEqualTo("image/x-icon");
    }

    @Test
    void keepsTheIconOnErrorsAndRemovesItWhenGone() {
        page("<html></html>");
        route("/favicon.ico", ICO);
        service.refresh(resource("/"), clients);

        routes.put("/favicon.ico", new Reply(503, new byte[0], null));
        now.set(now.get().plusHours(2));
        service.refresh(resource("/"), clients);
        assertThat(stored.get().getContent()).isEqualTo(ICO);

        routes.remove("/favicon.ico");
        now.set(now.get().plusHours(2));
        service.refresh(resource("/"), clients);
        assertThat(stored.get().getContent()).isNull();
    }

    @Test
    void rejectsNonImagesOversizedFilesAndPlainHttp() {
        page("<link rel=icon href=/text><link rel=icon href=/huge><link rel=icon href=http://localhost/plain.png>");
        route("/text", "<html>not an image</html>".getBytes(StandardCharsets.UTF_8));
        byte[] huge = new byte[ResourceFavicon.MAX_BYTES + 100];
        System.arraycopy(PNG, 0, huge, 0, PNG.length);
        route("/huge", huge);

        service.refresh(resource("/"), clients);

        assertThat(stored.get().getContent()).isNull();
        assertThat(requests).containsExactly("/", "/text", "/huge", "/favicon.ico");
    }

    @Test
    void sendsCredentialsOnlyToTheTargetHost() {
        String otherHost = "https://127.0.0.1:" + server.getAddress().getPort();
        page("<link rel=icon href=/moved>");
        routes.put("/moved", new Reply(302, new byte[0], otherHost + "/elsewhere.png"));
        route("/elsewhere.png", PNG);

        service.refresh(resource("/"), clients);

        assertThat(stored.get().getContent()).isEqualTo(PNG);
        assertThat(authorization).containsKeys("localhost/", "localhost/moved")
                .doesNotContainKey("127.0.0.1/elsewhere.png");
    }

    @Test
    void fetchesIconsOfPlainHttpTargetsSuchAsLocalhost() throws Exception {
        com.sun.net.httpserver.HttpServer plain = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        plain.createContext("/", exchange -> {
            byte[] body = exchange.getRequestURI().getPath().equals("/")
                    ? "<link rel=icon href=/i.png>".getBytes(StandardCharsets.UTF_8) : PNG;
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        plain.start();
        try {
            MonitoredResource local = MonitoredResource.builder().id(1L).name("Local").resourceType(ResourceType.HTTP)
                    .target("http://127.0.0.1:" + plain.getAddress().getPort() + "/").build();

            service.refresh(local, uri -> HttpClient.newHttpClient());

            assertThat(stored.get().getContent()).isEqualTo(PNG);
        } finally {
            plain.stop(0);
        }
    }

    @Test
    void downscalesLargeRasterIconsInsteadOfRejectingThem() throws Exception {
        java.awt.image.BufferedImage big = new java.awt.image.BufferedImage(900, 900, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.util.Random random = new java.util.Random(1);
        for (int x = 0; x < 900; x++) {
            for (int y = 0; y < 900; y++) {
                big.setRGB(x, y, 0xFF000000 | random.nextInt(0xFFFFFF));
            }
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(big, "png", out);
        assertThat(out.size()).isGreaterThan(ResourceFavicon.MAX_BYTES);
        page("<link rel=icon href=/big.png>");
        route("/big.png", out.toByteArray());

        service.refresh(resource("/"), clients);

        assertThat(stored.get().getContentType()).isEqualTo("image/png");
        assertThat(stored.get().getContent().length).isBetween(1, ResourceFavicon.MAX_BYTES);
        java.awt.image.BufferedImage small = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(stored.get().getContent()));
        assertThat(small.getWidth()).isEqualTo(64);
    }

    @Test
    void doesNothingWhenDisabled() {
        config.setFaviconEnabled(false);
        service.refresh(resource("/"), clients);
        assertThat(requests).isEmpty();
    }

    @Test
    void recognisesSvgByContent() {
        assertThat(FaviconService.detectImageType(
                "<?xml version=\"1.0\"?><!-- c --><svg xmlns=\"x\"/>".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("image/svg+xml");
        assertThat(FaviconService.detectImageType("<!doctype html><html>".getBytes(StandardCharsets.UTF_8))).isNull();
    }

    private void page(String html) {
        route("/", html.getBytes(StandardCharsets.UTF_8));
    }

    private void route(String path, byte[] body) {
        routes.put(path, new Reply(200, body, null));
    }

    private MonitoredResource resource(String path) {
        return MonitoredResource.builder()
                .id(1L).name("Test").resourceType(ResourceType.HTTP).target(base + path).build();
    }
}
