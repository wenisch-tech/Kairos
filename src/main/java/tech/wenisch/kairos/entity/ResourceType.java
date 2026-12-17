package tech.wenisch.kairos.entity;

public enum ResourceType {
    HTTP, DOCKER, TCP,
    /** Host reachability (ICMP echo where the JVM may send it). */
    PING,
    /** Name resolution, optionally compared with expected addresses. */
    DNS,
    /** Push monitor: the monitored job calls /api/heartbeat/{token}; no heartbeat in time means down. */
    HEARTBEAT,
    /** A single model reported by a LiteLLM proxy health endpoint. Created and updated by discovery only. */
    LITELLM_MODEL;

    private static final ResourceType[] MANUALLY_CREATABLE = {HTTP, DOCKER, TCP, PING, DNS, HEARTBEAT};
    private static final ResourceType[] PUBLICLY_SUBMITTABLE = {HTTP, DOCKER, TCP, PING, DNS};

    /** Types an admin/user may pick when creating a resource by hand (LITELLM_MODEL resources are discovery-managed). */
    public static ResourceType[] manuallyCreatable() {
        return MANUALLY_CREATABLE.clone();
    }

    /** Types an anonymous visitor may submit. Heartbeat monitors hand out a secret URL, so they are admin-only. */
    public static ResourceType[] publiclySubmittable() {
        return PUBLICLY_SUBMITTABLE.clone();
    }
}
