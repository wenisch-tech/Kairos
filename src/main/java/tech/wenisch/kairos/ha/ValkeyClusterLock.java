package tech.wenisch.kairos.ha;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Lock in Valkey. When Valkey cannot be reached the lock is granted anyway: the callers use it to avoid
 * duplicate work, and refusing work because the coordinator is down would be the worse failure.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "true")
public class ValkeyClusterLock implements ClusterLock {

    static final String UNAVAILABLE_TOKEN = "unavailable";

    private final StringRedisTemplate redis;
    private final KairosHaProperties properties;

    public ValkeyClusterLock(StringRedisTemplate redis, KairosHaProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    @Override
    public Optional<String> tryAcquire(String name, Duration ttl) {
        String token = UUID.randomUUID().toString();
        try {
            Boolean acquired = redis.opsForValue().setIfAbsent(properties.key("lock:" + name), token, ttl);
            return Boolean.TRUE.equals(acquired) ? Optional.of(token) : Optional.empty();
        } catch (RuntimeException ex) {
            log.debug("Valkey unavailable, granting lock '{}' without coordination: {}", name, ex.getMessage());
            return Optional.of(UNAVAILABLE_TOKEN);
        }
    }

    @Override
    public void release(String name, String token) {
        if (token == null || UNAVAILABLE_TOKEN.equals(token)) {
            return;
        }
        try {
            redis.execute(ValkeyLeaderElection.RELEASE_SCRIPT, List.of(properties.key("lock:" + name)), token);
        } catch (RuntimeException ex) {
            log.debug("Could not release lock '{}': {}", name, ex.getMessage());
        }
    }
}
