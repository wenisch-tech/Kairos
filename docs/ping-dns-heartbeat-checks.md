# Ping, DNS and Heartbeat Checks

Besides HTTP, Docker and TCP, Kairos can monitor host reachability, name resolution and scheduled jobs.
Create them under **Admin → Resources** like any other resource.

## Ping

The target is a host name or IP address, for example `192.168.1.1` or `router.internal`.

Kairos asks the JVM whether the host is reachable. When the process may send raw packets the JVM uses an ICMP echo request.
Otherwise (typical for containers without `NET_RAW`) it falls back to a TCP connection attempt to port 7, where a refused
connection still counts as a reply because the host answered. A host that silently drops that traffic can therefore look down
even though it is up. If you need a precise result, grant the container `NET_RAW` or use a [TCP check](tcp-checks.md) on a port you know is open.

The default timeout is 5 seconds and can be changed per resource.

## DNS

The target is the host name to resolve, for example `www.example.com`.

| Option | Meaning |
|--------|---------|
| Record type | `A`, `AAAA` or `A or AAAA` (default) |
| Expected addresses | Comma-separated IP addresses. **Every** listed address must be among the answers. Empty means the name only has to resolve. |

Kairos uses the system resolver, so it checks what the Kairos host itself sees. Other record types (MX, TXT, CNAME) are not supported.
The JVM may cache an answer for a short time, so a change can take up to about 30 seconds to show.

## Heartbeat (push monitoring)

Use this for jobs that run on their own schedule, such as backups or cron scripts. Instead of Kairos reaching out, the job reports in.

1. Create a resource of type `HEARTBEAT`. No target is needed.
2. Open the resource. It shows a **push URL** like `https://kairos.example.com/api/heartbeat/<token>`.
3. Call it at the end of every successful run, with `GET` or `POST`:

   ```bash
   backup.sh && curl -fsS https://kairos.example.com/api/heartbeat/<token>
   ```

4. Set the **expected interval** and **grace period** (defaults 300 s and 60 s).

The resource is `AVAILABLE` while the last heartbeat is no older than interval plus grace, and `NOT_AVAILABLE` after that.
A new resource stays `UNKNOWN` until its first heartbeat arrives, and only goes down if none comes within one full period after creation.

The check itself runs on the normal schedule of the type (1 minute by default), so a missed heartbeat is noticed within about that time.
Set the check interval of the resource to at most your heartbeat interval.

!!! warning
    Anyone who knows the push URL can report the job as alive. The token is not shown on the public dashboard or returned by the API,
    but it is part of the YAML export. Use **Create a new URL** on the resource if it leaks; the old URL stops working at once.
    Unknown and malformed tokens receive `404`. Paused resources still accept pings (and return `200`) so a monitor you resume does not start out with a false alarm.

Only administrators can create heartbeat resources. They cannot be submitted through the public "Submit Resource" form.

## Defaults

| Type | Check interval | Parallelism |
|------|----------------|-------------|
| PING | 1 minute | 5 |
| DNS | 5 minutes | 5 |
| HEARTBEAT | 1 minute | 2 |

Change them under **Admin → Resource types**. Maintenance windows, custom check intervals and notifications work for these types like for all others.
