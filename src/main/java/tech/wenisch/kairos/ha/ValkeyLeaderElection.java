package tech.wenisch.kairos.ha;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

/**
 * Leader election with a lease key in Valkey ({@code SET key id NX PX lease}).
 *
 * <p>The leader renews the lease while it still owns it. A replica only believes it is the leader as long as
 * its <em>own</em> monotonic clock says the last successful renewal is younger than the lease, so a leader that
 * loses contact with Valkey steps down by itself before another replica can take over.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "true")
public class ValkeyLeaderElection implements ClusterCoordinator {

    static final DefaultRedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);
    static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final ApplicationEventPublisher events;
    private final String leaderKey;
    private final String instanceId;
    private final Duration lease;
    private final Counter leaderChanges;
    private final AtomicBoolean started = new AtomicBoolean(false);

    private volatile boolean leader;
    /** {@link System#nanoTime()} value after which the current lease no longer counts. */
    private volatile long leaseDeadlineNanos;
    private volatile boolean valkeyUp = true;

    public ValkeyLeaderElection(StringRedisTemplate redis, KairosHaProperties properties,
                                ApplicationEventPublisher events, MeterRegistry meterRegistry) {
        this.redis = redis;
        this.events = events;
        this.leaderKey = properties.key("leader");
        this.instanceId = properties.resolveInstanceId();
        this.lease = Duration.ofSeconds(Math.max(3, properties.getLeader().getLeaseSeconds()));

        Gauge.builder("kairos_ha_leader", this, c -> c.isLeader() ? 1 : 0)
                .description("1 while this replica is the leader that runs checks and notifications")
                .register(meterRegistry);
        Gauge.builder("kairos_ha_valkey_up", this, c -> c.valkeyUp ? 1 : 0)
                .description("1 while the last Valkey call of the leader election succeeded")
                .register(meterRegistry);
        this.leaderChanges = Counter.builder("kairos_ha_leader_changes_total")
                .description("How often this replica gained or lost the leader role")
                .register(meterRegistry);
        log.info("High availability enabled; this replica is '{}'", instanceId);
    }

    @Override
    public boolean isLeader() {
        return leader && System.nanoTime() - leaseDeadlineNanos < 0;
    }

    @Override
    public boolean isHaEnabled() {
        return true;
    }

    @Override
    public String instanceId() {
        return instanceId;
    }

    /**
     * Elections only start once the application is fully up, so the first leader never begins checking before
     * the database seed data (resource type configs) exists.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        started.set(true);
        tick();
    }

    @Scheduled(fixedDelayString = "${kairos.ha.leader.renew-interval-seconds:5}", timeUnit = TimeUnit.SECONDS)
    public void tick() {
        if (!started.get()) {
            return;
        }
        long startedAt = System.nanoTime();
        try {
            if (leader) {
                renew(startedAt);
            } else {
                tryAcquire(startedAt);
            }
            markValkeyUp();
        } catch (RuntimeException ex) {
            markValkeyDown(ex);
            // Keep the role until the lease expires on our own clock; isLeader() already turns false by then.
        }
        if (leader && System.nanoTime() - leaseDeadlineNanos >= 0) {
            demote("the lease expired and could not be renewed");
        }
    }

    private void renew(long startedAt) {
        Long renewed = redis.execute(RENEW_SCRIPT, List.of(leaderKey), instanceId, String.valueOf(lease.toMillis()));
        if (renewed != null && renewed > 0) {
            leaseDeadlineNanos = startedAt + lease.toNanos();
        } else {
            demote("another replica holds the lease");
        }
    }

    private void tryAcquire(long startedAt) {
        Boolean acquired = redis.opsForValue().setIfAbsent(leaderKey, instanceId, lease);
        if (Boolean.TRUE.equals(acquired)) {
            leaseDeadlineNanos = startedAt + lease.toNanos();
            leader = true;
            leaderChanges.increment();
            log.info("This replica '{}' is now the leader", instanceId);
            events.publishEvent(new LeaderChangedEvent(true));
        }
    }

    private void demote(String reason) {
        if (!leader) {
            return;
        }
        leader = false;
        leaderChanges.increment();
        log.warn("This replica '{}' is no longer the leader: {}", instanceId, reason);
        events.publishEvent(new LeaderChangedEvent(false));
    }

    private void markValkeyUp() {
        if (!valkeyUp) {
            log.info("Valkey is reachable again");
        }
        valkeyUp = true;
    }

    private void markValkeyDown(RuntimeException ex) {
        if (valkeyUp) {
            log.warn("Valkey is not reachable ({}); the leader role is kept only until its lease expires", ex.getMessage());
        }
        valkeyUp = false;
    }

    /** Hands the lease over immediately on a clean shutdown, so a rolling update does not wait for the lease to expire. */
    @PreDestroy
    public void release() {
        boolean wasLeader = leader;
        leader = false;
        started.set(false);
        if (!wasLeader) {
            return;
        }
        try {
            redis.execute(RELEASE_SCRIPT, List.of(leaderKey), instanceId);
            log.info("Released the leader lease");
        } catch (RuntimeException ex) {
            log.warn("Could not release the leader lease ({}); it expires on its own", ex.getMessage());
        }
    }
}
