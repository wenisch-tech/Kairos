// Behaviour of the "Manage Resources" admin page: filtering, selection, drag-and-drop layout, dialogs.
import Alpine from 'alpinejs';

const GROUP_ACTIONS = new Set(['add-to-group', 'move-to-group', 'remove-from-group']);

Alpine.data('resourcesAdmin', () => ({
  query: '',
  type: '',
  state: '',
  selected: [],
  bulkAction: '',
  bulkGroup: '',
  dirty: false,
  initialLayout: '',
  visibleCount: 0,
  dragging: null,
  announcement: '',

  init() {
    this.initialLayout = this.layout();
    this.$nextTick(() => this.applyFilter());
  },

  // ---- filtering -------------------------------------------------------
  rows() { return Array.from(this.$root.querySelectorAll('.res-row')); },
  applyFilter() {
    const q = this.query.trim().toLowerCase();
    let visible = 0;
    const seen = new Set();
    this.rows().forEach(row => {
      const d = row.dataset;
      const match = (!q || d.search.includes(q))
        && (!this.type || d.type === this.type)
        && (!this.state || (this.state === 'paused') === (d.active === 'false'));
      row.hidden = !match;
      if (match && !seen.has(d.resourceId)) { seen.add(d.resourceId); visible++; }
    });
    this.visibleCount = visible;
    this.$root.querySelectorAll('.group-section').forEach(section => {
      const total = section.querySelectorAll('.res-row').length;
      const shown = section.querySelectorAll('.res-row:not([hidden])').length;
      const counter = section.querySelector('[data-group-count]');
      if (counter) counter.textContent = shown === total ? String(total) : `${shown} of ${total}`;
      const filtering = q || this.type || this.state;
      // While filtering, hide groups with no hit, except groups that are simply empty.
      section.hidden = Boolean(filtering) && total > 0 && shown === 0;
      const empty = section.querySelector('.empty-group');
      if (empty) empty.hidden = total > 0;
    });
  },
  get filtering() { return Boolean(this.query.trim() || this.type || this.state); },
  clearFilter() { this.query = ''; this.type = ''; this.state = ''; this.applyFilter(); },

  // ---- selection -------------------------------------------------------
  toggleAll(checked) {
    this.selected = checked
      ? Array.from(new Set(this.rows().filter(r => !r.hidden).map(r => r.dataset.resourceId)))
      : [];
  },
  isSelected(id) { return this.selected.includes(String(id)); },
  get needsGroup() { return GROUP_ACTIONS.has(this.bulkAction); },
  get canApply() { return this.bulkAction && (!this.needsGroup || this.bulkGroup); },
  confirmBulk(event) {
    if (this.bulkAction === 'delete'
      && !confirm(`Delete ${this.selected.length} resource(s) including their check history? This cannot be undone.`)) {
      event.preventDefault();
    }
  },

  // ---- drag and drop layout -------------------------------------------
  layout() {
    return Array.from(this.$root.querySelectorAll('.res-list')).map(list => {
      const ids = Array.from(list.querySelectorAll('.res-row')).map(r => r.dataset.resourceId);
      return `${list.dataset.groupKey}:${ids.join(',')}`;
    }).join(';');
  },
  refreshDirty() {
    this.dirty = this.layout() !== this.initialLayout;
    this.$root.querySelectorAll('.res-list').forEach(list => {
      const hint = list.querySelector('.empty-group');
      if (hint) hint.hidden = list.querySelectorAll('.res-row').length > 0;
    });
    this.applyFilter();
  },
  dragStart(event) {
    const row = event.target.closest('.res-row');
    if (!row) return;
    this.dragging = row;
    row.classList.add('is-dragging');
    event.dataTransfer.effectAllowed = 'move';
    event.dataTransfer.setData('text/plain', row.dataset.resourceId);
  },
  announce(row) {
    const list = row.closest('.res-list');
    const group = list.closest('.group-section').querySelector('.group-name').textContent.trim();
    const position = Array.from(list.querySelectorAll('.res-row')).indexOf(row) + 1;
    const name = row.querySelector('.res-name span').textContent.trim();
    this.announcement = `${name} is now number ${position} in ${group}. Layout not saved yet.`;
  },
  dragEnd() {
    const moved = this.dragging;
    if (moved) moved.classList.remove('is-dragging');
    this.dragging = null;
    if (moved && this.layout() !== this.initialLayout) this.announce(moved);
    this.$root.querySelectorAll('.res-list.is-over').forEach(l => l.classList.remove('is-over'));
    this.refreshDirty();
  },
  dragOver(event) {
    if (!this.dragging) return;
    event.preventDefault();
    const list = event.currentTarget;
    this.$root.querySelectorAll('.res-list.is-over').forEach(l => { if (l !== list) l.classList.remove('is-over'); });
    list.classList.add('is-over');
    const after = this.rowAfter(list, event.clientY);
    if (after) list.insertBefore(this.dragging, after);
    else list.appendChild(this.dragging);
  },
  drop(event) { event.preventDefault(); this.dragEnd(); },
  rowAfter(list, y) {
    let closest = null;
    let best = Number.NEGATIVE_INFINITY;
    list.querySelectorAll('.res-row:not(.is-dragging):not([hidden])').forEach(row => {
      const box = row.getBoundingClientRect();
      const offset = y - box.top - box.height / 2;
      if (offset < 0 && offset > best) { best = offset; closest = row; }
    });
    return closest;
  },
  // Keyboard alternative for the drag handle: arrow keys move a row within its group.
  nudge(event, direction) {
    const row = event.target.closest('.res-row');
    const sibling = direction < 0 ? row.previousElementSibling : row.nextElementSibling;
    if (!sibling || !sibling.classList.contains('res-row')) return;
    if (direction < 0) row.parentElement.insertBefore(row, sibling);
    else row.parentElement.insertBefore(sibling, row);
    event.target.focus();
    this.announce(row);
    this.refreshDirty();
  },
  prepareLayout(event) {
    event.target.querySelector('[name=arrangement]').value = this.layout();
  },

  // ---- dialogs ---------------------------------------------------------
  openEditGroup(button) {
    const d = button.dataset;
    const form = document.getElementById('editGroupForm');
    form.action = d.updateUrl;
    form.querySelector('[name=name]').value = d.name;
    form.querySelector('[name=displayOrder]').value = d.order;
    form.querySelectorAll('[name=visibility]').forEach(r => { r.checked = r.value === d.visibility; });
    // A group cannot become a child of itself or of one of its own subgroups.
    const blocked = new Set((d.selfAndDescendants || '').split(',').filter(Boolean));
    const parent = form.querySelector('[name=parentId]');
    if (parent) {
      parent.querySelectorAll('option').forEach(o => { o.disabled = o.value !== '' && blocked.has(o.value); });
      parent.value = d.parent || '';
    }
    document.getElementById('editGroupDelete').action = d.deleteUrl;
    document.getElementById('editGroupDeleteName').textContent = d.name;
  },
  openGroupAssign(button) {
    const d = button.dataset;
    const form = document.getElementById('assignGroupsForm');
    form.action = d.updateUrl;
    form.querySelector('[name=displayOrder]').value = d.order;
    document.getElementById('assignGroupsName').textContent = d.name;
    const ids = (d.groupIds || '').split(',').filter(Boolean);
    form.querySelectorAll('[name=groupIds]').forEach(box => { box.checked = ids.includes(box.value); });
  }
}));
