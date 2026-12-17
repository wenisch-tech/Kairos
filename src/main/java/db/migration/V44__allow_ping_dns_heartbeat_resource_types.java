package db.migration;

/**
 * Drops the CHECK constraint (PostgreSQL) or ENUM column type (H2) that databases created by
 * earlier versions place on monitored_resource.resource_type, so PING, DNS and HEARTBEAT can be stored.
 * Same repair as V35, which listed the types known at the time.
 */
public class V44__allow_ping_dns_heartbeat_resource_types extends V35__allow_litellm_resource_type {
}
