package tech.wenisch.kairos.ha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tech.wenisch.kairos.KairosApplication;
import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.ResourceType;
import tech.wenisch.kairos.service.ResourceStatusStreamService;
import tech.wenisch.kairos.service.ResourceService;

/**
 * Two complete Kairos replicas against one PostgreSQL and one Valkey: leader election and failover, shared
 * sessions, and live updates that cross replicas.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class HighAvailabilityIntegrationTest {

    /** Shared by both replicas, otherwise they would not see each other. */
    private static final String KEY_PREFIX = "it" + System.nanoTime() + ":";

    private static ValkeyTestSupport valkey;
    private static PostgreSQLContainer postgres;
    private static ConfigurableApplicationContext replicaA;
    private static ConfigurableApplicationContext replicaB;

    @BeforeAll
    static void start() throws Exception {
        Assumptions.assumeTrue(ValkeyTestSupport.dockerAvailable(), "Docker is required for the HA tests");
        valkey = new ValkeyTestSupport();
        postgres = new PostgreSQLContainer("postgres:17-alpine");
        postgres.start();

        // Both replicas start at the same time, like the pods of a Deployment: Flyway and the seed data must cope.
        CompletableFuture<ConfigurableApplicationContext> a = CompletableFuture.supplyAsync(() -> run("replica-a"));
        CompletableFuture<ConfigurableApplicationContext> b = CompletableFuture.supplyAsync(() -> run("replica-b"));
        replicaA = a.get();
        replicaB = b.get();
    }

    @AfterAll
    static void stop() {
        for (ConfigurableApplicationContext context : new ConfigurableApplicationContext[] {replicaA, replicaB}) {
            if (context != null) {
                context.close();
            }
        }
        if (postgres != null) {
            postgres.stop();
        }
        if (valkey != null) {
            valkey.close();
        }
    }

    private static ConfigurableApplicationContext run(String podId) {
        // Command-line arguments outrank the test's own application.properties, which points at an in-memory H2.
        return new SpringApplicationBuilder(KairosApplication.class)
                .run(
                        "--server.port=0",
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.driver-class-name=org.postgresql.Driver",
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--spring.jpa.hibernate.ddl-auto=update",
                        "--spring.flyway.enabled=true",
                        "--spring.flyway.baseline-on-migrate=true",
                        "--spring.flyway.baseline-version=0",
                        "--spring.thymeleaf.cache=false",
                        "--kairos.ha.enabled=true",
                        "--kairos.ha.pod-id=" + podId,
                        "--kairos.ha.key-prefix=" + KEY_PREFIX,
                        "--kairos.ha.leader.lease-seconds=4",
                        "--kairos.ha.leader.renew-interval-seconds=1",
                        "--kairos.ha.valkey.host=" + valkey.container().getHost(),
                        "--kairos.ha.valkey.port=" + valkey.container().getMappedPort(6379),
                        "--server.servlet.session.cookie.same-site=none",
                        "--server.servlet.session.cookie.secure=true",
                        "--spring.main.banner-mode=off");
    }

    private static int port(ConfigurableApplicationContext context) {
        return ((WebServerApplicationContext) context).getWebServer().getPort();
    }

    private static ClusterCoordinator coordinator(ConfigurableApplicationContext context) {
        return context.getBean(ClusterCoordinator.class);
    }

    @Test
    @Order(1)
    void exactlyOneReplicaIsLeader() {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(List.of(coordinator(replicaA).isLeader(), coordinator(replicaB).isLeader()))
                        .containsExactlyInAnyOrder(true, false));
        assertThat(coordinator(replicaA)).isInstanceOf(ValkeyLeaderElection.class);
    }

    @Test
    @Order(2)
    void aSessionCreatedOnOneReplicaIsValidOnTheOther() throws Exception {
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        String base = "http://localhost:" + port(replicaA);

        HttpResponse<String> loginPage = client.send(
                HttpRequest.newBuilder(URI.create(base + "/login")).build(), HttpResponse.BodyHandlers.ofString());
        Matcher csrf = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"|value=\"([^\"]+)\"\\s+name=\"_csrf\"")
                .matcher(loginPage.body());
        assertThat(csrf.find()).as("csrf field on the login page").isTrue();
        String token = csrf.group(1) != null ? csrf.group(1) : csrf.group(2);
        String cookies = cookieHeader(loginPage);

        HttpResponse<String> login = client.send(HttpRequest.newBuilder(URI.create(base + "/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Cookie", cookies)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "username=admin%40kairos.local&password=admin&_csrf=" + token))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(login.statusCode()).isEqualTo(302);
        assertThat(login.headers().firstValue("Location").orElse("")).doesNotContain("error");
        String sessionCookies = cookieHeader(login);
        // The chart sets these cookie options through server.servlet.session.cookie.*; Spring Session must honour them.
        assertThat(login.headers().allValues("Set-Cookie"))
                .anySatisfy(cookie -> assertThat(cookie).startsWith("SESSION=").contains("SameSite=None").contains("Secure"));

        HttpResponse<String> otherReplica = client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port(replicaB) + "/admin/settings"))
                        .header("Cookie", sessionCookies).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(otherReplica.statusCode()).as("admin page on the replica that did not see the login").isEqualTo(200);
    }

    @Test
    @Order(3)
    void aLiveUpdateFromOneReplicaReachesABrowserConnectedToTheOther() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        List<String> lines = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> reader = CompletableFuture.runAsync(() -> {
            try {
                HttpResponse<java.io.InputStream> response = client.send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port(replicaB) + "/api/resources/stream"))
                                .header("Accept", "text/event-stream").build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                try (BufferedReader in = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        lines.add(line);
                    }
                }
            } catch (Exception ignored) {
                // the connection is closed when the test ends
            }
        });
        await().atMost(Duration.ofSeconds(10)).until(() -> lines.contains("event:connected"));

        // Events are only delivered for resources the browser may see, so the resource has to exist.
        MonitoredResource resource = replicaA.getBean(ResourceService.class).save(MonitoredResource.builder()
                .name("live-update")
                .resourceType(ResourceType.HTTP)
                .target("http://localhost:1/")
                .active(false)
                .build());
        replicaA.getBean(ResourceStatusStreamService.class).publishResourceChecking(resource);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(lines).contains("event:resource-checking");
            assertThat(lines).anyMatch(line -> line.startsWith("data:") && line.contains("\"resourceId\":" + resource.getId()));
        });
        reader.cancel(true);
    }

    @Test
    @Order(4)
    void theStandbyBecomesLeaderWhenTheLeaderStops() {
        ConfigurableApplicationContext leader = coordinator(replicaA).isLeader() ? replicaA : replicaB;
        ConfigurableApplicationContext standby = leader == replicaA ? replicaB : replicaA;
        assertThat(coordinator(standby).isLeader()).isFalse();

        leader.close();

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(coordinator(standby).isLeader()).isTrue());
    }

    private static String cookieHeader(HttpResponse<?> response) {
        StringBuilder cookies = new StringBuilder();
        for (String setCookie : response.headers().allValues("Set-Cookie")) {
            String pair = setCookie.split(";", 2)[0];
            if (cookies.length() > 0) {
                cookies.append("; ");
            }
            cookies.append(pair);
        }
        return cookies.toString();
    }
}
