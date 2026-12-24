package tech.wenisch.kairos.ha;

import java.net.InetAddress;
import java.time.Duration;
import java.util.UUID;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Getter;
import lombok.Setter;

/**
 * High-availability settings ({@code kairos.ha.*}). With {@code enabled=false} (the default) Kairos behaves as a
 * single instance and never talks to Valkey.
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "kairos.ha")
public class KairosHaProperties {

    /** Run several replicas that coordinate through Valkey. Requires PostgreSQL. */
    private boolean enabled = false;

    /** Name of this replica (the pod name on Kubernetes). Defaults to the host name. */
    private String podId;

    /** Prefix of every key and channel written to Valkey, so several installations can share one Valkey. */
    private String keyPrefix = "kairos:";

    /** Idle time after which a session expires. */
    private Duration sessionTimeout = Duration.ofMinutes(30);

    private final Leader leader = new Leader();
    private final Valkey valkey = new Valkey();

    @Getter
    @Setter
    public static class Leader {
        /** How long the leader lease is valid without a renewal. A crashed leader is replaced after this time. */
        private int leaseSeconds = 15;
        /** How often the leader renews its lease and followers try to take it over. */
        private int renewIntervalSeconds = 5;
    }

    @Getter
    @Setter
    public static class Valkey {
        private String host = "localhost";
        private int port = 6379;
        private int database = 0;
        private String username;
        private String password;
        private boolean tls = false;
        /** Connect and command timeout. Must stay far below the leader lease, otherwise a stuck Valkey stalls the election. */
        private Duration timeout = Duration.ofSeconds(2);
    }

    /** A unique name for this process: the pod name plus a random suffix, so a restarted pod never mistakes itself for its predecessor. */
    public String resolveInstanceId() {
        String base = podId;
        if (base == null || base.isBlank()) {
            try {
                base = InetAddress.getLocalHost().getHostName();
            } catch (Exception ex) {
                base = "kairos";
            }
        }
        return base + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public String key(String name) {
        return keyPrefix + name;
    }
}
