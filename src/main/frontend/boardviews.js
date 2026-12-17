// Landing-page board views: Recorder, Ledger, Group log.
// Timeline block timestamps are wall-clock strings in the configured Kairos zone, parsed as UTC so
// the UTC getters below give the zone's wall-clock time without any zone arithmetic.

const MAX_SECTIONS = 6; // the recorder splits whatever range is selected into up to six equal windows
const SVG_NS = 'http://www.w3.org/2000/svg';
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

let rangeMinutes = 1440;
const pageLoadedAt = Date.now();

function plural(n, unit) {
    return n + ' ' + unit + (n === 1 ? '' : 's');
}

/** "5 minutes", "hour", "24 hours", "3 days 4 hours": the noun phrase after "Last". */
export function describeRange(minutes) {
    if (minutes === 60) { return 'hour'; }
    if (minutes < 120) { return plural(minutes, 'minute'); }
    if (minutes < 48 * 60) {
        const h = Math.floor(minutes / 60), m = minutes % 60;
        return m === 0 ? plural(h, 'hour') : plural(h, 'hour') + ' ' + plural(m, 'minute');
    }
    const d = Math.floor(minutes / 1440), h = Math.round((minutes % 1440) / 60);
    return h === 0 ? plural(d, 'day') : plural(d, 'day') + ' ' + plural(h, 'hour');
}

/** "5m", "1h", "24h", "7d", "3h 20m": for the compact button label. */
export function shortRange(minutes) {
    if (minutes < 60) { return minutes + 'm'; }
    if (minutes < 2880) {
        const h = Math.floor(minutes / 60), m = minutes % 60;
        return m === 0 ? h + 'h' : h + 'h ' + m + 'm';
    }
    const d = Math.floor(minutes / 1440), h = Math.round((minutes % 1440) / 60);
    return h === 0 ? d + 'd' : d + 'd ' + h + 'h';
}

/** The current wall-clock time in the configured zone, in the same "UTC getters" convention as block timestamps. */
function wallClockNow() {
    const parts = getZoneDateTimeParts(new Date(), getKairosTimeZone());
    return new Date(Date.UTC(parts.year, parts.month - 1, parts.day, parts.hour, parts.minute, parts.second));
}

function pad(n) { return String(n).padStart(2, '0'); }

function axisLabel(d) {
    const clock = pad(d.getUTCHours()) + ':' + pad(d.getUTCMinutes());
    if (rangeMinutes < 30) { return clock + ':' + pad(d.getUTCSeconds()); }
    if (rangeMinutes <= 36 * 60) { return clock; }
    const day = MONTHS[d.getUTCMonth()] + ' ' + d.getUTCDate();
    return rangeMinutes <= 14 * 1440 ? day + ' ' + clock : day;
}

function minutesLabel(minutes) {
    if (minutes < 60) { return minutes + ' min'; }
    if (minutes < 2880) {
        const h = Math.floor(minutes / 60), m = minutes % 60;
        return m === 0 ? h + 'h' : h + 'h ' + m + 'm';
    }
    const d = Math.floor(minutes / 1440), h = Math.round((minutes % 1440) / 60);
    return h === 0 ? d + 'd' : d + 'd ' + h + 'h';
}

function latencyOf(block) {
    const v = block && block.latencyMs;
    return typeof v === 'number' && Number.isFinite(v) ? v : (v != null && !Number.isNaN(Number(v)) ? Number(v) : null);
}

/** How charts show the latency threshold: "line", "background" or "none" (admin setting). */
export function latencyThresholdStyle() {
    const meta = document.querySelector('meta[name="kairos-latency-threshold-style"]');
    const value = meta ? meta.getAttribute('content') : 'line';
    return value === 'background' || value === 'none' ? value : 'line';
}

/** The latency limit in ms of the resource type around this element, or null when there is none. */
export function latencyThresholdOf(element) {
    const holder = element && element.closest ? element.closest('[data-latency-threshold]') : null;
    const value = holder ? Number(holder.getAttribute('data-latency-threshold')) : 0;
    return Number.isFinite(value) && value > 0 ? value : null;
}

/**
 * Chart maximum that keeps the threshold in view, unless it is so far above the data that it would
 * flatten the graph (more than 2.5x the highest sample); then it is reported as out of range.
 */
export function chartTopWithThreshold(top, threshold) {
    if (threshold === null) { return { top: top, inRange: false }; }
    if (top <= 0 || threshold <= top * 2.5) { return { top: Math.max(top, threshold * 1.05), inRange: true }; }
    return { top: top, inRange: false };
}

function statusOf(block) {
    return block && block.status === 'available' ? 'available'
        : (block && block.status === 'not-available' ? 'not-available' : 'unknown');
}

function el(tag, cls) {
    const e = document.createElement(tag);
    if (cls) { e.className = cls; }
    return e;
}

function summariseSection(blocks, bucketMinutes) {
    let up = 0, down = 0, none = 0, sum = 0, count = 0, max = 0;
    blocks.forEach(function(b) {
        const s = statusOf(b);
        if (s === 'available') { up++; } else if (s === 'not-available') { down++; } else { none++; }
        const l = latencyOf(b);
        if (l !== null) { sum += l; count++; max = Math.max(max, l); }
    });
    const known = up + down;
    return {
        up: up, down: down, none: none, total: blocks.length,
        availability: known === 0 ? null : (up / known) * 100,
        downMinutes: Math.max(1, Math.round(down * bucketMinutes)),
        avg: count ? Math.round(sum / count) : null,
        max: count ? Math.round(max) : null
    };
}

// green: nothing down; amber: under a quarter of the window down; red: a quarter or more (1 h of a 4 h window)
function sectionState(sum) {
    if (sum.up + sum.down === 0) { return 'none'; }
    if (sum.down === 0) { return 'ok'; }
    return sum.down / sum.total >= 0.25 ? 'bad' : 'warn';
}

function sectionLabel(sum, state) {
    if (state === 'none') { return 'no data'; }
    if (state === 'ok') { return '100%'; }
    return minutesLabel(sum.downMinutes) + ' down';
}

export function isBoardMode(mode) {
    return mode === 'recorder' || mode === 'ledger' || mode === 'grouplog';
}

function sectionCount(n) { return Math.min(MAX_SECTIONS, n); }

function buildAxis(blocks) {
    document.querySelectorAll('.rec-axis .rec-ticks').forEach(function(ticks) {
        ticks.textContent = '';
        if (!blocks.length) { return; }
        const k = sectionCount(blocks.length);
        const end = wallClockNow();
        const start = new Date(end.getTime() - rangeMinutes * 60000);
        for (let s = 0; s < k; s++) {
            const t = el('span', 'rec-tick');
            t.style.left = (s / k * 100) + '%';
            t.textContent = axisLabel(new Date(start.getTime() + rangeMinutes * 60000 * s / k));
            ticks.appendChild(t);
        }
        const now = el('span', 'rec-tick rec-tick-now');
        now.style.left = '100%';
        now.textContent = 'now';
        ticks.appendChild(now);
        if (rangeMinutes <= 36 * 60) {
            const midnight = Date.UTC(end.getUTCFullYear(), end.getUTCMonth(), end.getUTCDate());
            if (midnight > start.getTime()) {
                const m = el('span', 'rec-midnight');
                m.style.left = ((midnight - start.getTime()) / (rangeMinutes * 60000) * 100) + '%';
                m.title = 'Midnight';
                ticks.appendChild(m);
            }
        }
    });
}

function drawGraph(chart, blocks) {
    const svg = chart.querySelector('svg');
    const scale = chart.querySelector('[data-role="recorder-scale"]');
    if (!svg) { return; }
    svg.textContent = '';
    const n = blocks.length;
    const lat = blocks.map(latencyOf);
    const known = lat.filter(function(v) { return v !== null; });
    const peak = known.length ? Math.max.apply(null, known) : 0;
    const threshold = latencyThresholdOf(chart);
    const style = threshold === null ? 'none' : latencyThresholdStyle();
    const fit = chartTopWithThreshold(peak, style === 'none' ? null : threshold);
    const top = fit.top;
    if (scale) {
        const peakText = peak > 0 ? Math.round(peak) + ' ms' : '';
        scale.textContent = style === 'none' ? peakText
            : (peakText ? peakText + ' · ' : '') + 'limit ' + Math.round(threshold) + ' ms' + (fit.inRange ? '' : ' (above)');
    }
    const H = 40, W = n - 1 || 1;
    const y = function(v) { return H - 3 - (top > 0 ? (v / top) * (H - 8) : 0); };

    // latency threshold: a tinted zone above it, or a dashed line
    if (style !== 'none' && fit.inRange) {
        const ty = y(threshold);
        if (style === 'background') {
            const zone = document.createElementNS(SVG_NS, 'rect');
            zone.setAttribute('x', 0);
            zone.setAttribute('y', 0);
            zone.setAttribute('width', W);
            zone.setAttribute('height', Math.max(0, ty));
            zone.setAttribute('class', 'rc-limit-zone');
            svg.appendChild(zone);
        } else {
            const limit = document.createElementNS(SVG_NS, 'line');
            limit.setAttribute('x1', 0);
            limit.setAttribute('x2', W);
            limit.setAttribute('y1', ty);
            limit.setAttribute('y2', ty);
            limit.setAttribute('class', 'rc-limit-line');
            limit.setAttribute('vector-effect', 'non-scaling-stroke');
            svg.appendChild(limit);
        }
    }

    // outage bands
    blocks.forEach(function(b, i) {
        if (statusOf(b) === 'not-available') {
            const r = document.createElementNS(SVG_NS, 'rect');
            r.setAttribute('x', Math.max(0, i - 0.5));
            r.setAttribute('width', 1);
            r.setAttribute('y', 0);
            r.setAttribute('height', H);
            r.setAttribute('class', 'rc-band');
            svg.appendChild(r);
        }
    });

    // response-time line and area, broken where there is no sample
    let seg = [];
    const flush = function() {
        if (seg.length > 1) {
            const pts = seg.map(function(p) { return p[0] + ',' + p[1]; }).join(' ');
            const area = document.createElementNS(SVG_NS, 'polygon');
            area.setAttribute('points', seg[0][0] + ',' + H + ' ' + pts + ' ' + seg[seg.length - 1][0] + ',' + H);
            area.setAttribute('class', 'rc-area');
            svg.appendChild(area);
            const line = document.createElementNS(SVG_NS, 'polyline');
            line.setAttribute('points', pts);
            line.setAttribute('class', 'rc-line');
            line.setAttribute('vector-effect', 'non-scaling-stroke');
            svg.appendChild(line);
        }
        seg = [];
    };
    lat.forEach(function(v, i) {
        if (v === null) { flush(); } else { seg.push([i, y(v)]); }
    });
    flush();
    svg.setAttribute('viewBox', '0 0 ' + W + ' ' + H);
}

function buildSections(body, blocks) {
    const strip = body.querySelector('[data-role="recorder-sections"]');
    const labels = body.querySelector('[data-role="recorder-secs"]');
    if (!strip || !labels) { return; }
    strip.textContent = '';
    labels.textContent = '';
    const n = blocks.length;
    const k = sectionCount(n);
    strip.style.gridTemplateColumns = labels.style.gridTemplateColumns = 'repeat(' + k + ', 1fr)';
    const end = wallClockNow();
    const start = new Date(end.getTime() - rangeMinutes * 60000);
    const bucketMinutes = rangeMinutes / n;
    for (let s = 0; s < k; s++) {
        const slice = blocks.slice(Math.round(s * n / k), Math.round((s + 1) * n / k));
        const sum = summariseSection(slice, bucketMinutes);
        const state = sectionState(sum);
        const win = axisLabel(new Date(start.getTime() + rangeMinutes * 60000 * s / k))
            + ' – ' + (s === k - 1 ? 'now' : axisLabel(new Date(start.getTime() + rangeMinutes * 60000 * (s + 1) / k)));
        const block = el('span', 'sid-block sid-' + state);
        block.setAttribute('data-section', String(s));
        block.setAttribute('tabindex', '0');
        const tip = win + ' · ' + (sum.availability === null ? 'no data'
            : sum.availability.toFixed(sum.availability === 100 ? 0 : 1) + '% available')
            + (sum.avg !== null ? ' · avg ' + sum.avg + ' ms, max ' + sum.max + ' ms' : '');
        block.setAttribute('aria-label', tip);
        block.setAttribute('data-tip', tip);
        strip.appendChild(block);
        const lab = el('span', 'sec-label sec-' + state);
        lab.textContent = sectionLabel(sum, state);
        labels.appendChild(lab);
    }
}

function highlightSection(index) {
    document.querySelectorAll('[data-view="recorder"] .rec-body').forEach(function(body) {
        body.classList.toggle('sec-active', index !== null);
        body.querySelectorAll('.sid-block').forEach(function(b) {
            b.classList.toggle('is-on', index !== null && b.getAttribute('data-section') === String(index));
        });
    });
    document.querySelectorAll('[data-view="recorder"] .rec-axis').forEach(function(a) {
        a.classList.toggle('sec-active', index !== null);
    });
}

export function initializeBoardInteractions() {
    const root = document.querySelector('[data-view="recorder"]');
    if (!root || root.dataset.bound) { return; }
    root.dataset.bound = 'true';
    const tip = el('div', 'rec-tip');
    tip.hidden = true;
    tip.setAttribute('role', 'tooltip');
    document.body.appendChild(tip);
    const show = function(block) {
        highlightSection(Number(block.getAttribute('data-section')));
        tip.textContent = block.getAttribute('data-tip') || '';
        tip.hidden = false;
        const r = block.getBoundingClientRect();
        tip.style.left = Math.round(r.left + r.width / 2) + 'px';
        tip.style.top = Math.round(r.top - 8) + 'px';
    };
    const hide = function() { highlightSection(null); tip.hidden = true; };
    root.addEventListener('mouseover', function(e) {
        const b = e.target.closest ? e.target.closest('.sid-block') : null;
        if (b) { show(b); }
    });
    root.addEventListener('mouseout', function(e) {
        if (e.target.closest && e.target.closest('.sid-block')) { hide(); }
    });
    root.addEventListener('focusin', function(e) {
        const b = e.target.closest ? e.target.closest('.sid-block') : null;
        if (b) { show(b); }
    });
    root.addEventListener('focusout', hide);
}

export function updateRecorderView(container, blocks) {
    const body = container.querySelector('[data-role="recorder-body"]');
    if (!body || !Array.isArray(blocks) || blocks.length === 0) { return; }
    const chart = body.querySelector('[data-role="recorder-chart"]');
    if (chart) { drawGraph(chart, blocks); }
    buildSections(body, blocks);
    buildAxis(blocks);
}

function ledgerStrip(container, blocks) {
    const strip = container.querySelector('[data-role="ledger-strip"]');
    if (!strip || !Array.isArray(blocks)) { return; }
    strip.textContent = '';
    const threshold = latencyThresholdStyle() === 'none' ? null : latencyThresholdOf(container);
    blocks.forEach(function(b) {
        const latency = latencyOf(b);
        const slow = threshold !== null && statusOf(b) === 'available' && latency !== null && latency > threshold;
        strip.appendChild(el('span', slow ? 'ls-slow' : 'ls-' + statusOf(b)));
    });
}

function stateWord(status) {
    return status === 'available' ? 'Up' : (status === 'not-available' ? 'Down' : 'No data yet');
}

export function updateLedgerRow(container, status, blocks) {
    const state = container.querySelector('[data-role="ledger-state"]');
    if (state) {
        state.classList.toggle('is-up', status === 'available');
        state.classList.toggle('is-down', status === 'not-available');
        state.classList.toggle('is-none', status === 'unknown');
        // Server text carries the streak ("Up for 4 days"); keep it while the live state still agrees.
        if (state.getAttribute('data-server-state') !== status) {
            state.textContent = stateWord(status);
            const detail = container.querySelector('[data-role="ledger-detail"]');
            if (detail) { detail.textContent = ''; }
        }
    }
    ledgerStrip(container, blocks);
}

export function updateStatusWord(container, status) {
    const word = container.querySelector('[data-role="status-word"]');
    if (!word) { return; }
    word.textContent = status === 'available' ? 'Up' : (status === 'not-available' ? 'Down' : 'No data');
    word.classList.toggle('is-down', status === 'not-available');
}

/** Re-scopes everything on the board that is not driven by timeline blocks to the selected range. */
export function applyRangeToBoardViews(minutes) {
    rangeMinutes = minutes;
    const phrase = describeRange(minutes);
    const elapsedSeconds = (Date.now() - pageLoadedAt) / 1000;
    const inRange = function(item) {
        return Number(item.getAttribute('data-end-age')) + elapsedSeconds <= minutes * 60;
    };

    document.querySelectorAll('[data-role="range-caption"]').forEach(function(caption) {
        caption.textContent = phrase;
    });

    document.querySelectorAll('[data-view="ledger"] .lg-list').forEach(function(list) {
        let visible = 0;
        list.querySelectorAll('.lg-pill').forEach(function(pill) {
            const show = inRange(pill);
            pill.hidden = !show;
            if (show) { visible++; }
        });
        const none = list.querySelector('[data-role="range-none"]');
        if (none) {
            none.hidden = visible > 0;
            none.textContent = 'No outages in the last ' + phrase;
        }
    });

    document.querySelectorAll('[data-view="grouplog"] .gl-group').forEach(function(group) {
        let visible = 0;
        group.querySelectorAll('.ev').forEach(function(event) {
            const show = inRange(event);
            event.hidden = !show;
            if (show) { visible++; }
        });
        const rail = group.querySelector('.ev-rail');
        if (rail) { rail.hidden = visible === 0; }
        const clear = group.querySelector('[data-role="range-clear"]');
        if (clear) {
            clear.hidden = visible > 0;
            const text = clear.querySelector('[data-role="range-clear-text"]');
            if (text) { text.textContent = 'No outages in the last ' + phrase + '.'; }
        }
    });
}
