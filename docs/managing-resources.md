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

The pencil in a group header opens the group dialog: name, **visibility** and **order** on the landing page. Deleting a group does not delete its resources; they lose that group (and become ungrouped if it was their only one). Its subgroups are not deleted either: they move up to the parent of the deleted group (or become top-level groups).

### Nested groups

A group can have a **parent group** (choose it in the group dialog), so you can build hierarchies such as *Production / EU / Databases*. Nesting has no depth limit; a group cannot be moved below itself or one of its own subgroups.

- A resource is assigned to a group directly; it counts towards every ancestor of that group as well. The counters and status dot of a parent group on the landing page roll up all subgroups (a resource is counted once).
- On the landing page, subgroups appear as collapsible sections inside their parent. The card view and the board views list each group by its full path. In the board views a parent group lists the resources of all its subgroups too.
- The group page (`/groups/{id}`) shows a breadcrumb, links to the direct subgroups and the resources of the group and all subgroups. The embed widget for a group (`/embed/status?groupId=`) covers the subtree as well.
- **Visibility is inherited and can only be restricted:** a subgroup is never more visible than its parent. The most restrictive setting along the chain applies, so hiding a group hides everything below it.
- Maintenance windows and notification policies scoped to a group also cover its subgroups.
- On the resources admin page, subgroups are indented below their parent. Resources are still moved with drag and drop; groups are moved by changing their parent in the group dialog. Groups created by a discovery service are marked *Discovery* and offer sync, edit and delete for the service.

## Editing a resource

The resource edit page is split into sections: *General* (name, type, target, groups, order), *Check behaviour* (interval, timeout, failure/recovery thresholds, TLS) and one section for the type-specific options (HTTP assertions, DNS, heartbeat, Docker). See [HTTP assertions and maintenance](http-assertions-and-maintenance.md) and [Ping, DNS and Heartbeat](ping-dns-heartbeat-checks.md).
