package tech.wenisch.kairos.ha;

/**
 * Decides which replica does the monitoring work (checks, discovery syncs, notifications, retention).
 * Without high availability the single instance is always the leader.
 */
public interface ClusterCoordinator {

    /** True while this replica holds a valid leader lease. Cheap, never blocks on the network. */
    boolean isLeader();

    /** True when several replicas coordinate through Valkey. */
    boolean isHaEnabled();

    /** Unique name of this replica. */
    String instanceId();

    /** Runs the job only on the leader; followers skip it silently. */
    default void runIfLeader(Runnable job) {
        if (isLeader()) {
            job.run();
        }
    }
}
