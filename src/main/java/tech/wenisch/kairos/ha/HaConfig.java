package tech.wenisch.kairos.ha;

import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.data.redis.RedisSessionRepository;
import org.springframework.session.data.redis.config.annotation.web.http.EnableRedisHttpSession;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import lombok.extern.slf4j.Slf4j;

/**
 * Everything that only exists in high-availability mode. Spring Boot's own Redis and Session auto-configuration
 * is switched off in {@code application.properties}, so a single-instance install never creates a Valkey client.
 */
@Slf4j
@Configuration
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "true")
@EnableRedisHttpSession(redisNamespace = "kairos:session")
public class HaConfig {

    @Bean
    public LettuceConnectionFactory valkeyConnectionFactory(KairosHaProperties properties, Environment environment) {
        KairosHaProperties.Valkey valkey = properties.getValkey();
        failFastOnUnsupportedDatabase(environment);

        RedisStandaloneConfiguration server = new RedisStandaloneConfiguration(valkey.getHost(), valkey.getPort());
        server.setDatabase(valkey.getDatabase());
        if (valkey.getUsername() != null && !valkey.getUsername().isBlank()) {
            server.setUsername(valkey.getUsername());
        }
        if (valkey.getPassword() != null && !valkey.getPassword().isBlank()) {
            server.setPassword(valkey.getPassword());
        }

        // Reject commands while disconnected instead of queueing them: the leader must notice a lost Valkey quickly.
        ClientOptions options = ClientOptions.builder()
                .autoReconnect(true)
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(valkey.getTimeout()).build())
                .build();
        LettuceClientConfiguration.LettuceClientConfigurationBuilder client = LettuceClientConfiguration.builder()
                .commandTimeout(valkey.getTimeout())
                .shutdownTimeout(Duration.ofSeconds(1))
                .clientOptions(options);
        if (valkey.isTls()) {
            client.useSsl();
        }
        log.info("Using Valkey at {}:{} (database {}, tls={})", valkey.getHost(), valkey.getPort(),
                valkey.getDatabase(), valkey.isTls());
        return new LettuceConnectionFactory(server, client.build());
    }

    @Bean
    public StringRedisTemplate valkeyTemplate(LettuceConnectionFactory valkeyConnectionFactory) {
        return new StringRedisTemplate(valkeyConnectionFactory);
    }

    @Bean
    public RedisMessageListenerContainer valkeyListenerContainer(LettuceConnectionFactory valkeyConnectionFactory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(valkeyConnectionFactory);
        // Reconnect to the pub/sub channel on its own after a Valkey restart.
        container.setRecoveryInterval(5_000L);
        return container;
    }

    @Bean
    public SessionRepositoryCustomizer<RedisSessionRepository> sessionTimeoutCustomizer(KairosHaProperties properties) {
        return repository -> repository.setDefaultMaxInactiveInterval(properties.getSessionTimeout());
    }

    /** Several replicas cannot share an embedded H2 file, so refuse to start instead of corrupting data. */
    private static void failFastOnUnsupportedDatabase(Environment environment) {
        String url = environment.getProperty("spring.datasource.url", "");
        if (url.startsWith("jdbc:h2:")) {
            throw new IllegalStateException(
                    "kairos.ha.enabled=true requires a shared PostgreSQL database, but spring.datasource.url is '"
                            + url + "'. Configure SPRING_DATASOURCE_URL for PostgreSQL or disable high availability.");
        }
    }
}
