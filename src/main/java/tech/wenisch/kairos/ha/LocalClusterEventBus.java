package tech.wenisch.kairos.ha;

import java.util.function.BiConsumer;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "false", matchIfMissing = true)
public class LocalClusterEventBus implements ClusterEventBus {

    private volatile BiConsumer<String, Object> listener;

    @Override
    public void subscribe(BiConsumer<String, Object> listener) {
        this.listener = listener;
    }

    @Override
    public void publish(String eventName, Object payload) {
        BiConsumer<String, Object> current = listener;
        if (current != null) {
            current.accept(eventName, payload);
        }
    }
}
