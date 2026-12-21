# HTTP assertions, per-resource timing and maintenance windows

## HTTP check assertions

Each HTTP resource can define, on its edit page:

- **Method, headers and body** sent with the request. `Host`, `Content-Length`, `Connection`, `Expect` and `Upgrade` are managed by Kairos and rejected. One `Name: value` per line.
- **Expected status codes**, e.g. `200-299,301`. Empty keeps the default behaviour.
- **Body keyword**, optionally a regular expression, optionally inverted (the check fails when the keyword is present). A mismatch is reported as `KEYWORD_MISMATCH`.
- **Follow redirects** (default on).

Invalid specs are rejected by the edit form and by `POST /api/resources` (HTTP 400).

## Per-resource interval, timeout and thresholds

- **Check interval** (minimum 30 s) and **timeout** (1–300 s) override the values of the resource type. Leave empty to inherit.
- **Failure / recovery threshold** (1–100 consecutive checks) override the type defaults for opening and closing outages.

## Maintenance windows

Under **Admin → Maintenance** you can schedule windows (one-off, daily or weekly) for all resources, selected groups (including their subgroups) or selected resources. During a window checks are recorded as *unknown* with error code `MAINTENANCE`; no outages are opened, no notifications are sent and uptime is not affected. Recurrence is evaluated in the configured display time zone. The dashboard shows a banner for ongoing windows, limited to those affecting resources the visitor can see.
