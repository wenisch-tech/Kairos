package tech.wenisch.kairos.ha;

import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Fans live updates out through a Valkey pub/sub channel. Every replica receives every event and pushes it to
 * its own browsers; the payload travels as JSON text and is forwarded as such.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "true")
public class ValkeyClusterEventBus implements ClusterEventBus, MessageListener {

    private final StringRedisTemplate redis;
    private final RedisMessageListenerContainer container;
    private final String channel;
    private final JsonMapper mapper = JsonMapper.builder().build();

    private volatile BiConsumer<String, Object> listener;

    public ValkeyClusterEventBus(StringRedisTemplate redis, RedisMessageListenerContainer container,
                                 KairosHaProperties properties) {
        this.redis = redis;
        this.container = container;
        this.channel = properties.key("events");
    }

    @PostConstruct
    void register() {
        container.addMessageListener(this, new ChannelTopic(channel));
    }

    @Override
    public void subscribe(BiConsumer<String, Object> listener) {
        this.listener = listener;
    }

    @Override
    public void publish(String eventName, Object payload) {
        try {
            String message = mapper.createObjectNode()
                    .put("event", eventName)
                    .set("payload", mapper.valueToTree(payload))
                    .toString();
            redis.convertAndSend(channel, message);
        } catch (RuntimeException ex) {
            // Valkey is down: at least the browsers connected to this replica keep their live updates.
            log.debug("Could not publish '{}' to Valkey, delivering locally only: {}", eventName, ex.getMessage());
            BiConsumer<String, Object> current = listener;
            if (current != null) {
                current.accept(eventName, payload);
            }
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        BiConsumer<String, Object> current = listener;
        if (current == null) {
            return;
        }
        try {
            JsonNode node = mapper.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
            current.accept(node.path("event").asString(), node.path("payload").toString());
        } catch (RuntimeException ex) {
            log.debug("Ignoring malformed cluster event: {}", ex.getMessage());
        }
    }
}
