# Dashboard Views

The landing page can show your resources in five views. Visitors switch between them with the view switcher above the list, and the choice is remembered in their browser.

| View | What it shows |
| Timeline | A status strip per resource (24 h, 7 d or 30 d). |
| Recorder | A 24 h response-time graph per resource, split into six 4-hour sections. Each section is coloured (green = 100 %, amber = under an hour down, red = an hour or more down, hatched = no data) and labelled. Hover or focus a section to highlight the same window across the group. |
| Ledger | The state in words ("Up for 4 days", "Down for 2h 18m"), the last outages, a 24 h strip and 30-day availability. |
| Cards | One tile per resource. |
| Group | Per group: who is up or down right now, then a rail of the group's recent outages, or "All clear". |

## Time range

The range picker above the list applies to every view: presets for 5m, 30m, 1h, 24h, 7d and 30d, and **Custom** for any amount from 5 minutes to 90 days (type a number and pick minutes, hours or days). The choice is remembered in the browser.

- Timeline and Cards use it for their status strips and availability.
- Recorder splits the range into up to six equal windows, so "4-hour windows" become whatever the range divides into. A window is red once a quarter of it is down, amber for less, hatched when there is no data.
- Ledger shows availability for the range and only the outages that touch it.
- Group lists only the outages that touch the range.

Ranges shorter than about 90 minutes use one-minute blocks, so a 5-minute view shows five blocks. History is only available as far back as the configured check-history retention.

## Configuring views (Admin → Settings)

- **Views available to visitors**: untick a view to hide it from everyone who is not an administrator. At least one view must stay enabled.
- **Default view**: the view shown first. `Automatic` keeps the previous behaviour (Group view once the number of groups reaches the auto-group threshold, otherwise Timeline). A specific default must be one of the enabled views. Visitors who picked a view earlier keep their own choice as long as it is still enabled.

Administrators always see all views so they can preview what others get.

## Notes

- The 30-day availability in the Ledger is derived from recorded outages, not from counting checks.
- Past outages do not store an error code, so only a currently active outage shows one.
- Existing installations get all views enabled and `Automatic` as default (migration `V47`).

## Latency threshold

Each resource type can have a latency threshold (**Admin -> Resource Types -> Latency threshold (ms)**; `0` means no limit). A check slower than the threshold still counts as available; the threshold only marks it in the charts. **Admin -> Settings -> Latency threshold display** decides how, for all types:

| Setting | Detail page and Recorder chart | Ledger strip |
|---------|--------------------------------|--------------|
| Line | Dashed line at the threshold; slower samples on the detail chart are drawn in amber | Slow checks are amber |
| Colored background | The area above the threshold is tinted | Slow checks are amber |
| None | Nothing is marked | Nothing is marked |

The charts include the threshold in their scale unless it is more than 2.5 times the slowest sample, in which case the label says it is above the chart.


## Nested groups

Groups can contain subgroups (see [Managing resources and groups](managing-resources.md#nested-groups)). In the timeline view subgroups are nested inside their parent's section; the card view labels each group with its full path. In the three board views (recorder, ledger, group log) a parent group lists the resources of all its subgroups, so its counters always match what is shown.
