package tech.wenisch.kairos.ha;

import java.util.function.BiConsumer;

/**
 * Delivers live-update events to the browsers connected to <em>every</em> replica. Without high availability the
 * event is handed straight to the local listener.
 */
public interface ClusterEventBus {

    /** Registers the (single) consumer that pushes an event to the locally connected clients. */
    void subscribe(BiConsumer<String, Object> listener);

    /** Sends an event to all replicas, including this one. The payload must be JSON-serializable. */
    void publish(String eventName, Object payload);
}
