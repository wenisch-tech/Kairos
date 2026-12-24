package tech.wenisch.kairos.ha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class ValkeyLeaderElectionTest {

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

    private final List<Object> events = new CopyOnWriteArrayList<>();
    private final ApplicationEventPublisher publisher = new ApplicationEventPublisher() {
        @Override
        public void publishEvent(Object event) {
            events.add(event);
        }

        @Override
        public void publishEvent(ApplicationEvent event) {
            events.add(event);
        }
    };

    private ValkeyLeaderElection election(KairosHaProperties properties, StringRedisTemplate redis) {
        ValkeyLeaderElection election = new ValkeyLeaderElection(redis, properties, publisher, new SimpleMeterRegistry());
        election.onReady();
        return election;
    }

    @Test
    void onlyOneReplicaBecomesLeaderAndTheOtherTakesOverAfterRelease() {
        KairosHaProperties properties = valkey.properties(5);
        StringRedisTemplate redis = valkey.template();
        ValkeyLeaderElection first = election(properties, redis);
        ValkeyLeaderElection second = election(properties, redis);

        first.tick();
        second.tick();

        assertThat(first.isLeader()).isTrue();
        assertThat(second.isLeader()).isFalse();
        assertThat(events).containsExactly(new LeaderChangedEvent(true));

        first.release();
        assertThat(first.isLeader()).isFalse();

        second.tick();
        assertThat(second.isLeader()).isTrue();
    }

    @Test
    void aCrashedLeaderIsReplacedOnceItsLeaseExpires() throws Exception {
        KairosHaProperties properties = valkey.properties(3);
        StringRedisTemplate redis = valkey.template();
        ValkeyLeaderElection crashed = election(properties, redis);
        ValkeyLeaderElection standby = election(properties, redis);
        crashed.tick();
        assertThat(crashed.isLeader()).isTrue();

        // The crashed replica never renews again, the standby keeps trying.
        await().atMost(Duration.ofSeconds(8)).pollInterval(Duration.ofMillis(300)).untilAsserted(() -> {
            standby.tick();
            assertThat(standby.isLeader()).isTrue();
        });
        // The old leader notices on its own clock that its lease is over, even without talking to Valkey.
        assertThat(crashed.isLeader()).isFalse();
    }

    @Test
    void theLeaderRenewsItsLeaseAndKeepsTheRole() throws Exception {
        KairosHaProperties properties = valkey.properties(3);
        StringRedisTemplate redis = valkey.template();
        ValkeyLeaderElection leader = election(properties, redis);
        ValkeyLeaderElection standby = election(properties, redis);
        leader.tick();

        for (int i = 0; i < 6; i++) {
            Thread.sleep(700);
            leader.tick();
            standby.tick();
        }

        assertThat(leader.isLeader()).isTrue();
        assertThat(standby.isLeader()).isFalse();
    }

    @Test
    void aLeaderThatLosesValkeyStepsDownWhenItsLeaseRunsOut() {
        try (ValkeyTestSupport own = new ValkeyTestSupport()) {
            KairosHaProperties properties = own.properties(3);
            ValkeyLeaderElection leader = election(properties, own.template());
            leader.tick();
            assertThat(leader.isLeader()).isTrue();

            own.container().stop();

            await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
                leader.tick();
                assertThat(leader.isLeader()).isFalse();
            });
            assertThat(events).contains(new LeaderChangedEvent(false));
        }
    }
}
