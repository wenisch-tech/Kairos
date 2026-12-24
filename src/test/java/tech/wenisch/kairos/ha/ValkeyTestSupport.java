package tech.wenisch.kairos.ha;

import java.time.Duration;

import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/** Starts one throw-away Valkey for a test class. Tests are skipped when Docker is not available. */
final class ValkeyTestSupport implements AutoCloseable {

    static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private final GenericContainer<?> container =
            new GenericContainer<>(DockerImageName.parse("valkey/valkey:8-alpine")).withExposedPorts(6379);

    ValkeyTestSupport() {
        container.start();
    }

    GenericContainer<?> container() {
        return container;
    }

    KairosHaProperties properties(int leaseSeconds) {
        KairosHaProperties properties = new KairosHaProperties();
        properties.setEnabled(true);
        properties.setKeyPrefix("test" + System.nanoTime() + ":");
        properties.getLeader().setLeaseSeconds(leaseSeconds);
        properties.getValkey().setHost(container.getHost());
        properties.getValkey().setPort(container.getMappedPort(6379));
        properties.getValkey().setTimeout(Duration.ofSeconds(1));
        return properties;
    }

    StringRedisTemplate template() {
        RedisStandaloneConfiguration server = new RedisStandaloneConfiguration(container.getHost(), container.getMappedPort(6379));
        LettuceClientConfiguration client = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofSeconds(1)).build();
        LettuceConnectionFactory factory = new LettuceConnectionFactory(server, client);
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        return template;
    }

    @Override
    public void close() {
        container.stop();
    }
}
