package tech.wenisch.kairos.ha;

import java.time.Duration;

import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** A client pointed at a port nobody listens on. */
final class ValkeyTestSupportUnreachable {

    private ValkeyTestSupportUnreachable() {
    }

    static StringRedisTemplate template(KairosHaProperties properties) {
        RedisStandaloneConfiguration server = new RedisStandaloneConfiguration("127.0.0.1", properties.getValkey().getPort());
        LettuceClientConfiguration client = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofMillis(500)).build();
        LettuceConnectionFactory factory = new LettuceConnectionFactory(server, client);
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        return template;
    }
}
