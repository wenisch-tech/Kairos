package tech.wenisch.kairos.service.channel;

import tech.wenisch.kairos.entity.MonitoredResource;
import tech.wenisch.kairos.entity.NotificationProvider;
import tech.wenisch.kairos.entity.NotificationProviderType;

/** Delivers a {@link NotificationMessage} to one kind of provider. */
public interface ChannelNotifier {

    NotificationProviderType type();

    /**
     * @param resource the affected resource, or null for a test message. Used for the "ignore TLS" setting.
     * @throws RuntimeException when the service rejected the message or could not be reached
     */
    void send(NotificationProvider provider, NotificationMessage message, MonitoredResource resource);
}
