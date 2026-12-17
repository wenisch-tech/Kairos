# Notification Providers

A **notification provider** defines a single delivery channel — the server, credentials, and format used to send messages. Providers are configured once and then reused across any number of [policies](policies.md).

Navigate to **Admin → Notification Providers** to create and manage providers.

---

## Email (SMTP)

Sends outage notifications as plain-text emails via any SMTP server that supports STARTTLS or plain connections.

| Field | Description |
|---|---|
| **SMTP Host** | Hostname of the mail server, e.g. `smtp.example.com` |
| **SMTP Port** | Port number — typically `587` (STARTTLS) or `465` (implicit TLS) |
| **Use STARTTLS** | Enable STARTTLS negotiation (recommended) |
| **SMTP Username** | Login user for the mail server |
| **SMTP Password** | Login password for the mail server |
| **Sender Email** | `From:` address that appears in the delivered message |
| **Recipient Email** | `To:` address that receives the notifications |

The email subject includes the resource name and event type. The body contains the resource name, type, target, and outage start/end times.

**Example configuration:**

| Field | Value |
|---|---|
| SMTP Host | `smtp.gmail.com` |
| SMTP Port | `587` |
| Use STARTTLS | ✔ |
| SMTP Username | `alerts@example.com` |
| SMTP Password | (app password) |
| Sender Email | `alerts@example.com` |
| Recipient Email | `team@example.com` |

!!! tip
    Use an **app password** rather than your primary account password when authenticating with Google or Microsoft SMTP servers.

---

## Discord

Posts a rich embed (colored card) to a Discord channel via a webhook URL created in the channel settings.

| Field | Description |
|---|---|
| **Discord Webhook URL** | Full webhook URL from Discord channel settings, e.g. `https://discord.com/api/webhooks/…` |

- Outage start embeds are colored **red**.
- Outage end embeds are colored **green**.
- Both include the resource name, type, target, and timestamp.

**How to get the webhook URL:**

1. Open the Discord channel → **Edit Channel** → **Integrations** → **Webhooks**.
2. Click **New Webhook**, give it a name, and copy the URL.

---

## Mattermost

Posts a colored message attachment to a Mattermost channel via an [incoming webhook](https://developers.mattermost.com/integrate/webhooks/incoming/).

| Field | Description |
|---|---|
| **Mattermost Incoming Webhook URL** | e.g. `https://mattermost.example.com/hooks/xxxxxxxxxxxxxxxxxxxxxxxxxx` |
| **Channel override** | Optional. Channel name, or `@username` for a direct message. Requires the webhook to allow overrides |
| **Username override** | Optional display name for messages. Defaults to `Kairos` |

Messages are posted as **Kairos** with the Kairos logo. Mattermost only applies this if a system admin has enabled both of these under **System Console → Integrations → Integration Management**:

- **Enable integrations to override usernames**
- **Enable integrations to override profile picture icons**

Otherwise messages appear under the name and picture of the user who created the webhook. The logo is loaded from `https://wenisch.tech/solutions/kairos/docs/img/kairos.png`.

- Each message has a markdown headline (so push notifications and email digests show content) plus a colored attachment: **red** for outage start, **green** for resolved.
- The attachment includes the resource name, type, target, start time, and on recovery the resolution time and **duration**. HTTP(S) targets are linked from the title, and the attachment carries a Kairos footer and timestamp.

### Grouped outage messages

Outages that happen together are combined: Kairos waits until no further outage event has arrived for 30 seconds (at most 2 minutes) and then posts one message listing all affected resources, for example "10 outages started". Recoveries are grouped the same way. A single outage looks as described above, delayed by the same wait.

The waiting times can be changed with `KAIROS_NOTIFICATIONS_GROUP_WAIT` and `KAIROS_NOTIFICATIONS_GROUP_MAX_WAIT` (for example `10s`, `5m`; `0s` disables the wait).

**How to get the webhook URL:** in Mattermost open **Integrations → Incoming Webhooks → Add Incoming Webhook**, pick a channel and copy the URL.

---

## Slack

Posts a colored attachment through a Slack [incoming webhook](https://api.slack.com/messaging/webhooks).

| Field | Description |
|---|---|
| **Incoming Webhook URL** | e.g. `https://hooks.slack.com/services/T000/B000/XXXX`. The webhook decides the channel. |

---

## Microsoft Teams

Sends an Adaptive Card to a **Power Automate workflow** (the successor of the retired Office 365 connector webhooks).

1. In Teams open the channel → **Workflows** → use the template **Post to a channel when a webhook request is received**.
2. Copy the generated URL into **Workflow URL**.

---

## Telegram

Sends a message through the Telegram Bot API.

| Field | Description |
|---|---|
| **Bot token** | Create a bot with @BotFather and copy its token. |
| **Chat ID** | The numeric id of a chat, group or channel (for example `-1001234567890`), or `@channelname` for a public channel. The bot must be a member. |

The token is never written to the log. Error messages show `<bot token>` instead.

---

## PagerDuty

Uses the Events API v2 with an **integration key** from a PagerDuty service integration.

- An outage **triggers** an incident (severity `error`). The recovery **resolves** it. Both use one deduplication key per resource, so repeated outages of the same resource update one incident at a time.
- The **test** button triggers and immediately resolves a test incident.
- Certificate expiry warnings open an incident with severity `warning` that you resolve in PagerDuty.

---

## Ignoring TLS errors

Webhook, Discord, Mattermost, Slack, Teams, Telegram, PagerDuty and GitLab providers have an **Ignore TLS certificate and hostname errors** option for self-signed or internal endpoints. It is enabled by default for new providers. Independently of that option, TLS errors are also ignored when the resource that triggered the notification has **Ignore TLS** (`skipTLS`) enabled.

!!! warning
    Ignoring TLS errors disables certificate and hostname verification, so the connection can be intercepted. Use it only for trusted networks.

---

## Webhook

Sends an HTTP `POST` request to any URL you specify. You control the exact JSON body via a template with placeholder substitution.

| Field | Description |
|---|---|
| **Webhook URL** | HTTP/HTTPS endpoint that receives the POST |
| **Body Template** | JSON body sent with the request; leave blank to use the default payload |

**Available placeholders:**

| Placeholder | Value |
|---|---|
| `{{event_type}}` | `OUTAGE_STARTED` or `OUTAGE_ENDED` |
| `{{resource_name}}` | Display name of the monitored resource |
| `{{resource_type}}` | `HTTP`, `DOCKER`, or `TCP` |
| `{{resource_target}}` | URL, image, or `host:port` being monitored |
| `{{outage_start}}` | ISO-8601 datetime when the outage began |
| `{{outage_end}}` | ISO-8601 datetime when the outage ended (empty for active outages) |

**Default payload** (used when the body template is blank):

```json
{
  "event": "OUTAGE_STARTED",
  "resource": "My Service",
  "type": "HTTP",
  "target": "https://example.com",
  "started": "2026-05-04T18:00:00",
  "ended": ""
}
```

The `Content-Type` header is always `application/json`.

!!! note
    The webhook call times out after 10 seconds. Failures are logged but do not block other notifications.

---

## GitLab Incident Management

Integrates with GitLab's built-in incident management. When an outage starts, Kairos opens a GitLab incident in the target project. When the outage ends, Kairos closes the incident and updates its description with the resolution time.

| Field | Description |
|---|---|
| **GitLab Base URL** | Root URL of your GitLab instance, e.g. `https://gitlab.com` |
| **Project ID or Path** | Numeric project ID (e.g. `42`) or URL path (e.g. `mygroup/myproject`) |
| **Personal Access Token** | Token with the `api` scope |

**Behaviour:**

| Event | GitLab action |
|---|---|
| `OUTAGE_STARTED` | `POST /api/v4/projects/{id}/issues` with `issue_type=incident` |
| `OUTAGE_ENDED` | `PUT /api/v4/projects/{id}/issues/{iid}` — sets `state_event=close` and updates the description with the end timestamp |

The GitLab issue IID is persisted internally so the correct incident is closed when the outage resolves, even across application restarts.

**Creating a Personal Access Token:**

1. Go to **User Settings → Access Tokens** on your GitLab instance.
2. Create a token with the **`api`** scope.
3. Copy the token value and paste it into the provider form (it is stored and masked immediately).

!!! warning
    The token requires the `api` scope. Tokens with only `read_api` cannot create or update issues.

---

## Testing a Provider

Each provider has a **Send Test** button on the providers list page. The test:

- **Email** — sends a test email to the configured recipient
- **Discord** — posts a test message embed to the channel
- **Mattermost** — posts a test attachment to the channel
- **Webhook** — fires a `POST` with a sample payload
- **GitLab** — performs a `GET` on the configured project to verify connectivity and token validity (no incident is created)

Test results are shown in the admin UI as a success or error flash message.
