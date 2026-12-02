# Certificate Details

HTTP resources with an `https://` target record the server certificate on every check. It is shown in the **Certificate** card on the resource detail page.

## What is shown

| Field | Meaning |
|---|---|
| Issued to / Issued by | Subject and issuer of the server certificate |
| Valid for | DNS names and IP addresses (subject alternative names) |
| Key usage | Extended key usage, for example TLS server authentication |
| Valid from / until | Validity period, in the configured time zone |
| Public key, signature algorithm, serial number, SHA-256 | Technical identifiers |
| Served by | Host that presented the certificate (the final host after redirects) |
| Last checked | When the certificate was last read |

Only the server (leaf) certificate is recorded, not the chain.

## Badges

- **Expired** / **Expires soon** (30 days or less) / days left
- **Not yet valid**
- **Verification failed**: the TLS handshake was rejected, for example because the certificate is expired, untrusted or issued for another host. Kairos connects once more without verification, and without credentials, to read the certificate.
- **Not verified**: the resource uses `skipTLS`.

If the target cannot be reached at all, the last recorded certificate stays visible.

## Visibility

The card follows the same rule as the target URL: it is hidden from anonymous visitors unless URLs are always displayed.

## Expiry notifications

Enable **Certificate Expiry** on a [notification policy](notifications/policies.md). Each certificate triggers at most two notifications: when it has 30 days or less left, and when it has expired. A renewed certificate starts over. Failed deliveries are not retried, and a policy enabled after a notification was sent only receives later ones.

| Provider | Behaviour |
|---|---|
| Email, Discord, Mattermost | Message with resource, target, issuer and expiry date |
| GitLab | Opens a regular issue, which is not closed automatically |
| Webhook | `event` is `CERTIFICATE_EXPIRING` or `CERTIFICATE_EXPIRED`. Custom templates can use `{{certificate_expires}}` and `{{certificate_issuer}}`; outage placeholders are empty |
