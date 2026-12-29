# High Availability

Kairos can run as several replicas, for example as a Kubernetes Deployment with two or three pods. The replicas
coordinate through [Valkey](https://valkey.io) (Redis-compatible), so losing a pod or rolling out an upgrade does
not interrupt monitoring or the web UI.

High availability is **off by default**. A single instance with the embedded H2 database needs no Valkey and behaves
exactly as before.

## How it works

| Concern | With high availability |
|---------|------------------------|
| Checks, discovery syncs, deferred notifications, retention jobs | Run on **one leader replica only**. The others stay idle until they take over. |
| Leader election | Lease key in Valkey (`SET NX PX`). The leader renews it every 5 s; the lease lasts 15 s. A crashed leader is replaced within about 15 s, a cleanly stopped one (rolling update) within a second or two. |
| Web UI and API | Served by **every** replica. |
| Login sessions | Stored in Valkey (Spring Session), so a request may hit any replica and a pod loss does not log users out. |
| OIDC login state | Stored in Valkey for five minutes, so the callback may reach a different replica than the one that started the login. |
| Live dashboard updates (SSE) | The leader publishes every status change to a Valkey channel; each replica forwards it to its own browsers. |
| Recent checks list (admin) | Shared through a capped list in Valkey. |
| Duplicate protection | A manual "Check now" on any replica takes a short per-resource lock, so it never overlaps a scheduled check. Notifications are claimed with a cluster-wide lock in addition to the existing database check. |
| Startup | Replicas that start together take turns: a PostgreSQL advisory lock guards the Flyway migration, and another lock guards seeding the default data. |

A replica only believes it is the leader as long as its **own** clock says the last successful renewal is younger
than the lease. A leader that loses contact with Valkey therefore steps down by itself before another replica can
take over. Scheduled checks that were queued while a replica was leader are skipped once it is no longer leader.

## Requirements

- **PostgreSQL.** Replicas cannot share the embedded H2 file store. Kairos refuses to start with
  `kairos.ha.enabled=true` and an H2 URL, and the Helm chart refuses to render.
- **A reachable Valkey** (or Redis 6+). It holds only short-lived data (lease, sessions, live updates), so it does not
  need persistence. Protect it with a password and restrict network access: sessions are stored as Java-serialized
  objects, so anybody who can write to Valkey could forge a session.
- **The JVM image.** The GraalVM native image decides its beans at build time and is built without high availability.
- At least two replicas, ideally on different nodes.

## Kubernetes (Helm)

```bash
helm install kairos charts/kairos -n kairos --create-namespace \
  --set replicaCount=2 \
  --set env.SPRING_DATASOURCE_URL="jdbc:postgresql://postgres:5432/kairos" \
  --set env.SPRING_DATASOURCE_USERNAME="kairos" \
  --set env.SPRING_JPA_DATABASE_PLATFORM="org.hibernate.dialect.PostgreSQLDialect" \
  --set secrets.SPRING_DATASOURCE_PASSWORD="your-password" \
  --set ha.enabled=true \
  --set ha.valkey.host="valkey.kairos.svc" \
  --set ha.valkey.existingSecret="valkey-auth"
```

With `ha.enabled=true` the chart additionally

- passes the Valkey connection and the pod name to Kairos (`KAIROS_HA_*`),
- uses a `RollingUpdate` with `maxUnavailable: 0`,
- prefers to schedule the replicas on different nodes (unless you set your own `affinity`),
- creates a `PodDisruptionBudget` with `minAvailable: 1`,
- fails the install early when `replicaCount < 2`, the Valkey host is missing, persistence is enabled, or the database
  is H2.

| Value | Default | Description |
|-------|---------|-------------|
| `ha.enabled` | `false` | Switch high availability on |
| `ha.valkey.host` / `port` / `database` | `""` / `6379` / `0` | Valkey connection |
| `ha.valkey.tls` | `false` | Connect with TLS |
| `ha.valkey.username` | `""` | ACL user, if used |
| `ha.valkey.existingSecret` / `passwordKey` | `""` / `password` | Secret that holds the Valkey password (preferred) |
| `ha.valkey.password` | `""` | Plain password, stored in the chart's Secret |
| `ha.leader.leaseSeconds` | `15` | Time until a crashed leader is replaced |
| `ha.leader.renewIntervalSeconds` | `5` | How often the lease is renewed |
| `ha.sessionTimeout` | `30m` | Idle time until a login session expires |
| `ha.podDisruptionBudget.enabled` / `minAvailable` | `true` / `1` | PodDisruptionBudget |

## Application settings

All settings can be given as environment variables.

| Property | Environment variable | Default |
|----------|----------------------|---------|
| `kairos.ha.enabled` | `KAIROS_HA_ENABLED` | `false` |
| `kairos.ha.pod-id` | `KAIROS_HA_POD_ID` | host name |
| `kairos.ha.key-prefix` | `KAIROS_HA_KEY_PREFIX` | `kairos:` (change it when several installations share one Valkey) |
| `kairos.ha.session-timeout` | `KAIROS_HA_SESSION_TIMEOUT` | `30m` |
| `kairos.ha.leader.lease-seconds` | `KAIROS_HA_LEADER_LEASE_SECONDS` | `15` |
| `kairos.ha.leader.renew-interval-seconds` | `KAIROS_HA_LEADER_RENEW_INTERVAL_SECONDS` | `5` |
| `kairos.ha.valkey.host` / `port` / `database` | `KAIROS_HA_VALKEY_HOST` / `_PORT` / `_DATABASE` | `localhost` / `6379` / `0` |
| `kairos.ha.valkey.username` / `password` | `KAIROS_HA_VALKEY_USERNAME` / `_PASSWORD` | empty |
| `kairos.ha.valkey.tls` | `KAIROS_HA_VALKEY_TLS` | `false` |
| `kairos.ha.valkey.timeout` | `KAIROS_HA_VALKEY_TIMEOUT` | `2s` (keep it far below the lease) |

## Docker Compose (two replicas)

```yaml
services:
  postgres:
    image: postgres:17-alpine
    environment: { POSTGRES_DB: kairos, POSTGRES_USER: kairos, POSTGRES_PASSWORD: kairos }
  valkey:
    image: valkey/valkey:8-alpine
    command: ["valkey-server", "--requirepass", "change-me", "--save", "", "--appendonly", "no"]
  kairos-a: &kairos
    image: ghcr.io/wenisch-tech/kairos:latest
    environment: &env
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/kairos
      SPRING_DATASOURCE_USERNAME: kairos
      SPRING_DATASOURCE_PASSWORD: kairos
      SPRING_JPA_DATABASE_PLATFORM: org.hibernate.dialect.PostgreSQLDialect
      KAIROS_HA_ENABLED: "true"
      KAIROS_HA_VALKEY_HOST: valkey
      KAIROS_HA_VALKEY_PASSWORD: change-me
      KAIROS_HA_POD_ID: kairos-a
    depends_on: [postgres, valkey]
    ports: ["8081:8080"]
  kairos-b:
    <<: *kairos
    environment: { <<: *env, KAIROS_HA_POD_ID: kairos-b }
    ports: ["8082:8080"]
```

Put a load balancer in front of the replicas; no sticky sessions are needed.

## When Valkey is not available

Kairos prefers *no duplicate outages or notifications* over *continuous checking*:

- The leader cannot renew its lease and steps down once the lease expires. **Checks pause** until Valkey is back and a
  leader is elected again. A new leader starts with a clean slate and checks everything that is due right away.
- The web UI and API keep running, but **login sessions live in Valkey**: logged-in users are asked to sign in again
  and new logins fail while Valkey is down.
- Live updates only reach browsers connected to the replica that produced them; the dashboard otherwise keeps working.
- Locks that guard against duplicate work are granted anyway so that manual checks keep working.

Kairos exports `kairos_ha_leader` (1 on the leader), `kairos_ha_valkey_up` and `kairos_ha_leader_changes_total`. The
`/actuator/health` endpoint does not depend on Valkey, so a Valkey outage never takes the pods out of the Service.

## Metrics with several replicas

Prometheus scrapes every replica. The status gauges (`kairos_resource_status`, last check timestamp, outage state) are
refreshed from the database on followers every 30 seconds, so every replica reports the same state. Check counters
and latency histograms are produced by the replica that ran the check, i.e. the leader; query them with
`sum(...)` or filter on `kairos_ha_leader == 1`, and do not add up gauges of several replicas.

## Sizing and known limits

- Every replica has its own database connection pool (`SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE`, default 20).
  PostgreSQL's `max_connections` must cover `replicas x pool size`.
- A Mattermost batch that is still waiting to be sent when the leader changes is lost.
- When leadership changes, the new leader checks everything that is due immediately, so the checks after a failover
  can run slightly earlier than their interval.
- Sessions use Java serialization (Spring Session's default). Do not expose Valkey beyond the cluster.
