package tech.wenisch.kairos.ha;

import java.time.Duration;
import java.util.Optional;

/** A short-lived lock shared by all replicas. Without high availability every acquire succeeds. */
public interface ClusterLock {

    /** Tries to take the lock once. Returns a token to pass to {@link #release}, or empty when somebody else holds it. */
    Optional<String> tryAcquire(String name, Duration ttl);

    void release(String name, String token);

    /** Waits up to {@code wait} for the lock, runs the job while holding it, then releases it. */
    default void withLock(String name, Duration ttl, Duration wait, Runnable job) {
        long deadline = System.nanoTime() + wait.toNanos();
        Optional<String> token = tryAcquire(name, ttl);
        while (token.isEmpty() && System.nanoTime() - deadline < 0) {
            try {
                Thread.sleep(250);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for cluster lock " + name, ex);
            }
            token = tryAcquire(name, ttl);
        }
        if (token.isEmpty()) {
            throw new IllegalStateException("Could not acquire cluster lock '" + name + "' within " + wait);
        }
        try {
            job.run();
        } finally {
            release(name, token.get());
        }
    }
}
