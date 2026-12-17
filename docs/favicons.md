# Favicons

HTTP resources (both `http://` and `https://` targets) are shown with their own favicon on the dashboard, group dashboards and detail page. It replaces the globe icon in the type label; resources without a favicon keep the globe.

**Favicons are enabled by default** and cause additional requests from Kairos to your targets.

## Settings

Configured under **Admin → General Settings → Favicons**.

| Setting | Default | Description |
|---|---|---|
| Show favicons of HTTP(S) resources | On | Switches fetching and display on or off |
| Favicon refresh interval (minutes) | 60 | A favicon is fetched at most this often per resource |
| Hide favicons when URLs are hidden | Off | Off: everyone who can see the resource sees its favicon. On: favicons follow the "Always display URL" rule |

## How fetching works

- Fetching runs in the background after a check that received an HTTP response, so it does not affect check results or latency.
- Failed attempts count towards the interval. Changing a resource's target fetches again at the next check.
- Kairos looks for `<link rel="icon">`, `shortcut icon` and `apple-touch-icon` in the page and then tries `/favicon.ico`.
- The resource's proxy routing, `skipTLS` setting and the trusted root certificates apply. Basic Auth credentials are only sent to the target's own host.
- Favicon requests use the `User-Agent` `Kairos`.
- Icon URLs must be HTTPS. For a plain `http://` target (such as localhost or an intranet host) `http://` icon URLs are fetched too. Icons must be PNG, ICO, GIF, JPEG, WebP or SVG. They are stored at up to 256 KB; larger PNG, JPEG and GIF icons (up to 4 MB) are scaled down to 64 px automatically, while larger ICO, WebP and SVG files are skipped.
- A temporary error keeps the previous icon. It is removed when the page loads but no longer provides one.

Icons are stored in the Kairos database and served by Kairos, so visitors' browsers never contact the monitored target. A new or changed icon appears on the next page load.
