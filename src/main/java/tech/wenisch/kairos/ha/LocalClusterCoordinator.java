package tech.wenisch.kairos.ha;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Single-instance mode: this process is always the leader. */
@Component
@ConditionalOnProperty(name = "kairos.ha.enabled", havingValue = "false", matchIfMissing = true)
public class LocalClusterCoordinator implements ClusterCoordinator {

    @Override
    public boolean isLeader() {
        return true;
    }

    @Override
    public boolean isHaEnabled() {
        return false;
    }

    @Override
    public String instanceId() {
        return "local";
    }
}
