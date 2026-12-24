package tech.wenisch.kairos.ha;

import java.time.Duration;
import java.util.Optional;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "false", matchIfMissing = true)
public class LocalClusterLock implements ClusterLock {

    @Override
    public Optional<String> tryAcquire(String name, Duration ttl) {
        return Optional.of("local");
    }

    @Override
    public void release(String name, String token) {
        // nothing to release
    }
}
