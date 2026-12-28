package tech.wenisch.kairos.ha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

import tech.wenisch.kairos.service.CheckAuditEntry;

class ValkeyClusterCoordinationTest {

    private static ValkeyTestSupport valkey;

    @BeforeAll
    static void start() {
        Assumptions.assumeTrue(ValkeyTestSupport.dockerAvailable(), "Docker is required for the Valkey tests");
        valkey = new ValkeyTestSupport();
    }

    @AfterAll
    static void stop() {
        if (valkey != null) {
            valkey.close();
        }
    }

    @Test
    void lockIsExclusiveUntilReleased() {
        KairosHaProperties properties = valkey.properties(15);
        ValkeyClusterLock lock = new ValkeyClusterLock(valkey.template(), properties);

        Optional<String> first = lock.tryAcquire("check:1", Duration.ofSeconds(30));
        Optional<String> second = lock.tryAcquire("check:1", Duration.ofSeconds(30));
        Optional<String> other = lock.tryAcquire("check:2", Duration.ofSeconds(30));

        assertThat(first).isPresent();
        assertThat(second).isEmpty();
        assertThat(other).isPresent();

        lock.release("check:1", "not-the-owner");
        assertThat(lock.tryAcquire("check:1", Duration.ofSeconds(30))).isEmpty();

        lock.release("check:1", first.get());
        assertThat(lock.tryAcquire("check:1", Duration.ofSeconds(30))).isPresent();
    }

    @Test
    void withLockWaitsForTheHolderAndRunsOnce() {
        KairosHaProperties properties = valkey.properties(15);
        ValkeyClusterLock lock = new ValkeyClusterLock(valkey.template(), properties);
        String token = lock.tryAcquire("seed", Duration.ofSeconds(30)).orElseThrow();
        new Thread(() -> {
            try {
                Thread.sleep(600);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            lock.release("seed", token);
        }).start();

        List<String> ran = new CopyOnWriteArrayList<>();
        lock.withLock("seed", Duration.ofSeconds(30), Duration.ofSeconds(5), () -> ran.add("done"));

        assertThat(ran).containsExactly("done");
    }

    @Test
    void anEventPublishedByOneReplicaReachesTheListenersOfAllReplicas() {
        KairosHaProperties properties = valkey.properties(15);
        StringRedisTemplate redis = valkey.template();
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis.getConnectionFactory());
        container.afterPropertiesSet();
        container.start();

        ValkeyClusterEventBus replicaA = new ValkeyClusterEventBus(redis, container, properties);
        ValkeyClusterEventBus replicaB = new ValkeyClusterEventBus(redis, container, properties);
        replicaA.register();
        replicaB.register();
        List<String> receivedByA = new CopyOnWriteArrayList<>();
        List<String> receivedByB = new CopyOnWriteArrayList<>();
        replicaA.subscribe((event, payload) -> receivedByA.add(event + "|" + payload));
        replicaB.subscribe((event, payload) -> receivedByB.add(event + "|" + payload));

        replicaA.publish("resource-checking", Map.of("resourceId", 7));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(receivedByA).containsExactly("resource-checking|{\"resourceId\":7}");
            assertThat(receivedByB).containsExactly("resource-checking|{\"resourceId\":7}");
        });
        container.stop();
    }

    @Test
    void oidcLoginStateCanBeFinishedOnAnotherReplicaAndOnlyOnce() {
        KairosHaProperties properties = valkey.properties(15);
        StringRedisTemplate redis = valkey.template();
        ValkeyOAuth2AuthorizationRequestRepository replicaA = new ValkeyOAuth2AuthorizationRequestRepository(redis, properties);
        ValkeyOAuth2AuthorizationRequestRepository replicaB = new ValkeyOAuth2AuthorizationRequestRepository(redis, properties);
        OAuth2AuthorizationRequest authorizationRequest = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://idp.example.test/authorize")
                .clientId("kairos")
                .redirectUri("https://kairos.example.test/login/oauth2/code/oidc")
                .scope("openid")
                .state("state-123")
                .build();

        replicaA.saveAuthorizationRequest(authorizationRequest, new MockHttpServletRequest(), new MockHttpServletResponse());

        MockHttpServletRequest callback = new MockHttpServletRequest();
        callback.setParameter("state", "state-123");
        OAuth2AuthorizationRequest loaded = replicaB.loadAuthorizationRequest(callback);
        assertThat(loaded).isNotNull();
        assertThat(loaded.getClientId()).isEqualTo("kairos");
        assertThat(loaded.getGrantType()).isEqualTo(AuthorizationGrantType.AUTHORIZATION_CODE);

        assertThat(replicaB.removeAuthorizationRequest(callback, new MockHttpServletResponse())).isNotNull();
        assertThat(replicaA.removeAuthorizationRequest(callback, new MockHttpServletResponse())).isNull();
        assertThat(replicaA.loadAuthorizationRequest(callback)).isNull();
    }

    @Test
    void recentChecksAreSharedAndCapped() {
        KairosHaProperties properties = valkey.properties(15);
        ValkeyCheckAuditStore replicaA = new ValkeyCheckAuditStore(valkey.template(), properties);
        ValkeyCheckAuditStore replicaB = new ValkeyCheckAuditStore(valkey.template(), properties);

        for (int i = 0; i < 5; i++) {
            replicaA.add(new CheckAuditEntry(LocalDateTime.of(2026, 1, 1, 12, i), "Scheduled", "res-" + i,
                    "http://x", "System", "UP", (long) i), 3);
        }

        List<CheckAuditEntry> seenByB = replicaB.latest(3);
        assertThat(seenByB).extracting(CheckAuditEntry::resourceName).containsExactly("res-4", "res-3", "res-2");
        assertThat(seenByB.get(0).timestamp()).isEqualTo(LocalDateTime.of(2026, 1, 1, 12, 4));
    }

    @Test
    void lockFailsOpenWhenValkeyIsUnreachable() {
        KairosHaProperties properties = valkey.properties(15);
        properties.getValkey().setPort(1);
        StringRedisTemplate unreachable = ValkeyTestSupportUnreachable.template(properties);

        Optional<String> token = new ValkeyClusterLock(unreachable, properties).tryAcquire("check:1", Duration.ofSeconds(5));

        assertThat(token).contains(ValkeyClusterLock.UNAVAILABLE_TOKEN);
    }
}
