# Managing resources and groups

Everything lives under **Admin → Manage Resources**.

## The page

- **Groups are sections.** Each group is a collapsible section with its visibility badge (Public, Signed-in or Hidden) and a count. Resources that belong to no group are listed under **Ungrouped**. A resource in several groups appears in each of them, with the other groups shown as small chips.
- **Search and filter** by name, target or type, and by state (active / paused). Filters only hide rows, they never change data.
- **Add resource** and **New group** are in the page header, next to **Import** and **Export** (YAML, see [Import / Export](importexport.md)).

## Putting resources into groups

| Goal | How |
|------|-----|
| Reorder inside a group | Drag the grip handle, or focus it and use the arrow keys. |
| Move to another group | Drag the row into the other group. |
| Choose several groups for one resource | The *Choose groups* button on the row opens a checkbox dialog. |
| Change many resources at once | Tick the checkboxes; the toolbar turns into a bulk bar (see below). |

Dragging does not save immediately. A bar appears at the bottom with **Save layout** and **Discard**. Saving stores the order and, for every moved resource, makes its groups exactly the sections it now appears in.

## Bulk actions

Select resources with the checkboxes (the checkbox in the toolbar selects everything currently shown), then choose:

- **Add to group** – keeps existing groups and adds one.
- **Move to group** – replaces all groups with the chosen one.
- **Remove from group** / **Remove from all groups**
- **Pause checks** / **Resume checks** – paused resources are not checked and keep their history. Heartbeat monitors keep accepting pings.
- **Delete** – removes the resources together with their check history (asks for confirmation).

Single resources have the same pause/resume and delete buttons on their row.

## Groups

The pencil in a group header opens the group dialog: name, **visibility** and **order** on the landing page. Deleting a group does not delete its resources; they lose that group (and become ungrouped if it was their only one). Groups created by a discovery service are marked *Discovery* and offer sync, edit and delete for the service.

## Editing a resource

The resource edit page is split into sections: *General* (name, type, target, groups, order), *Check behaviour* (interval, timeout, failure/recovery thresholds, TLS) and one section for the type-specific options (HTTP assertions, DNS, heartbeat, Docker). See [HTTP assertions and maintenance](http-assertions-and-maintenance.md) and [Ping, DNS and Heartbeat](ping-dns-heartbeat-checks.md).
