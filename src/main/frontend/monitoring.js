import { isBoardMode, updateRecorderView, updateLedgerRow, updateStatusWord, initializeBoardInteractions, applyRangeToBoardViews, describeRange, shortRange, latencyThresholdStyle, latencyThresholdOf } from './boardviews.js';

const MIN_RANGE_MINUTES = 5;
const MAX_RANGE_MINUTES = 90 * 24 * 60;
const RANGE_HINT = 'Anything from 5 minutes to 90 days.';

function readThemeCookie() {
    const pairs = document.cookie.split(';').map(function(entry) {
        return entry.trim();
    });
    const themeEntry = pairs.find(function(entry) {
        return entry.startsWith('theme=');
    });
    if (!themeEntry) {
        return '';
    }
    const value = decodeURIComponent(themeEntry.slice('theme='.length));
    return value === 'light' || value === 'dark' ? value : '';
}

function detectPreferredTheme() {
    let stored;
    try { stored = localStorage.getItem('theme'); } catch {}
    if (stored === 'light' || stored === 'dark') {
        return stored;
    }
    const fromCookie = readThemeCookie();
    if (fromCookie) {
        return fromCookie;
    }
    const attrTheme = document.documentElement.getAttribute('data-theme');
    return attrTheme === 'dark' ? 'dark' : 'light';
}

function applyTheme(theme) {
    const normalized = theme === 'light' ? 'light' : 'dark';
    document.documentElement.setAttribute('data-theme', normalized);
    try { localStorage.setItem('theme', normalized); } catch {}
    document.documentElement.style.colorScheme = normalized;
    document.cookie = 'theme=' + encodeURIComponent(normalized) + '; path=/; max-age=31536000; samesite=lax';
    window.dispatchEvent(new CustomEvent('kairos:themechange', {
        detail: { theme: normalized }
    }));
    return normalized;
}

function toggleDarkMode() {
    const current = detectPreferredTheme();
    const next = current === 'dark' ? 'light' : 'dark';
    applyTheme(next);
}

function getKairosTimeZone() {
    const meta = document.querySelector('meta[name="kairos-time-zone"]');
    const configured = meta ? meta.getAttribute('content') : '';
    if (configured) {
        return configured;
    }
    return (Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC');
}

function getAvailabilityPercentageDecimals() {
    const meta = document.querySelector('meta[name="kairos-availability-decimals"]');
    const rawValue = meta ? Number.parseInt(meta.getAttribute('content') || '', 10) : NaN;
    if (!Number.isFinite(rawValue)) {
        return 2;
    }
    return Math.max(2, Math.min(5, rawValue));
}

function formatAvailabilityPercentage(value) {
    const decimals = getAvailabilityPercentageDecimals();
    return new Intl.NumberFormat(undefined, {
        minimumFractionDigits: decimals,
        maximumFractionDigits: decimals
    }).format(value) + '%';
}

function getZoneDateTimeParts(date, timeZone) {
    const formatter = new Intl.DateTimeFormat('en-US', {
        timeZone: timeZone,
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
        hourCycle: 'h23'
    });
    const parts = {};
    formatter.formatToParts(date).forEach(function(part) {
        if (part.type !== 'literal') {
            parts[part.type] = part.value;
        }
    });
    return {
        year: Number(parts.year),
        month: Number(parts.month),
        day: Number(parts.day),
        hour: Number(parts.hour),
        minute: Number(parts.minute),
        second: Number(parts.second)
    };
}

function parseDateTimeParts(value) {
    if (typeof value !== 'string' || value.length === 0) {
        return null;
    }
    const match = value.trim().match(/^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2})(?::(\d{2}))?)?/);
    if (!match) {
        return null;
    }
    return {
        year: Number(match[1]),
        month: Number(match[2]),
        day: Number(match[3]),
        hour: Number(match[4] || 0),
        minute: Number(match[5] || 0),
        second: Number(match[6] || 0)
    };
}

function parseKairosDateTime(value) {
    if (typeof value !== 'string' || value.length === 0) {
        return null;
    }
    const trimmed = value.trim();
    if (/[zZ]|[+-]\d{2}:?\d{2}$/.test(trimmed)) {
        const absolute = new Date(trimmed);
        return Number.isNaN(absolute.getTime()) ? null : absolute;
    }

    const input = parseDateTimeParts(trimmed);
    if (!input) {
        const parsed = new Date(trimmed);
        return Number.isNaN(parsed.getTime()) ? null : parsed;
    }
    return new Date(Date.UTC(input.year, input.month - 1, input.day, input.hour, input.minute, input.second));
}

function formatDateTime(date) {
    return new Intl.DateTimeFormat('en-US', {
        timeZone: getKairosTimeZone(),
        month: 'short',
        day: '2-digit',
        year: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
        hourCycle: 'h23'
    }).format(date);
}

function formatDateTimeSeconds(date) {
    const parts = getZoneDateTimeParts(date, getKairosTimeZone());
    return parts.year
        + '-' + String(parts.month).padStart(2, '0')
        + '-' + String(parts.day).padStart(2, '0')
        + ' ' + String(parts.hour).padStart(2, '0')
        + ':' + String(parts.minute).padStart(2, '0')
        + ':' + String(parts.second).padStart(2, '0');
}

function calculateStartDateTime(hours) {
    const now = new Date();
    const start = new Date(now.getTime() - hours * 60 * 60 * 1000);
    return start;
}

function initializeTimelineLabels() {
    const startLabels = document.querySelectorAll('[data-role="timeline-range-start"]');
    const endLabels = document.querySelectorAll('.timeline-label-end');
    
    if (startLabels.length === 0 && endLabels.length === 0) {
        return;
    }
    
    const now = new Date();
    const start = calculateStartDateTime(24);
    const startLabel = formatDateTime(start);
    const endLabel = formatDateTime(now);
    
    startLabels.forEach(function(labelElement) {
        labelElement.textContent = startLabel;
        labelElement.setAttribute('title', 'Start: ' + startLabel);
    });
    
    endLabels.forEach(function(labelElement) {
        labelElement.textContent = endLabel;
        labelElement.setAttribute('title', 'End: ' + endLabel);
    });
}

function waitForNextRenderStep(delayMs) {
    return new Promise(function(resolve) {
        window.setTimeout(resolve, delayMs);
    });
}

function isElementViewable(element) {
    if (!element || element.hidden || element.getClientRects().length === 0) {
        return false;
    }
    if (element.closest('[hidden]')) {
        return false;
    }
    const rect = element.getBoundingClientRect();
    const viewportHeight = window.innerHeight || document.documentElement.clientHeight || 0;
    return rect.bottom >= 0 && rect.top <= viewportHeight;
}

function initializeViewportAwareResourceState() {
    const resourceContainers = document.querySelectorAll(
        '.resource-row[data-resource-id], .resource-detail[data-resource-id], [data-view="cards"] [data-resource-id], .board-view [data-resource-id]'
    );
    if (resourceContainers.length === 0) {
        return;
    }

    function applyVisibility(container, isViewable) {
        container.classList.toggle('resource-not-viewable', !isViewable);
        if (!isViewable) {
            setRowChecking(container, false);
            return;
        }

        if (container._pendingResourceUpdate) {
            applyResourceUpdateToContainer(container, container._pendingResourceUpdate);
            container._pendingResourceUpdate = null;
        }

        if (container.dataset.resourceChecking === 'true') {
            setRowChecking(container, true);
        }
    }

    if (typeof IntersectionObserver === 'function') {
        const observer = new IntersectionObserver(function(entries) {
            entries.forEach(function(entry) {
                applyVisibility(entry.target, entry.isIntersecting);
            });
        }, {
            root: null,
            threshold: 0
        });

        resourceContainers.forEach(function(container) {
            applyVisibility(container, isElementViewable(container));
            observer.observe(container);
        });
        return;
    }

    function refreshVisibility() {
        resourceContainers.forEach(function(container) {
            applyVisibility(container, isElementViewable(container));
        });
    }

    let refreshScheduled = false;
    function scheduleRefresh() {
        if (refreshScheduled) {
            return;
        }
        refreshScheduled = true;
        window.requestAnimationFrame(function() {
            refreshScheduled = false;
            refreshVisibility();
        });
    }

    refreshVisibility();
    window.addEventListener('scroll', scheduleRefresh, { passive: true });
    window.addEventListener('resize', scheduleRefresh);
}

function initializeViewModeSwitcher() {
    const switcher = document.querySelector('[data-role="view-mode-switcher"]');
    if (!switcher) {
        return;
    }

    const buttons = switcher.querySelectorAll('button[data-view-mode]');
    const storageKey = switcher.getAttribute('data-view-mode-storage-key') || 'viewMode';
    const initialViewMode = switcher.getAttribute('data-initial-view-mode');
    const availableModes = Array.from(buttons)
        .map(function(button) {
            return button.getAttribute('data-view-mode');
        })
        .filter(function(mode) {
            return mode === 'timeline' || mode === 'cards' || isBoardMode(mode);
        });
    const hasTimelineMode = availableModes.indexOf('timeline') !== -1;
    const defaultMode = hasTimelineMode ? 'timeline' : (availableModes[0] || 'timeline');
    let savedViewMode;
    try { savedViewMode = localStorage.getItem(storageKey); } catch {}

    function normalizeViewMode(mode) {
        if (mode && availableModes.indexOf(mode) !== -1) {
            return mode;
        }
        return defaultMode;
    }

    function setViewMode(mode) {
        const normalizedMode = normalizeViewMode(mode);

        // Update button states
        buttons.forEach(function(btn) {
            const isActive = btn.getAttribute('data-view-mode') === normalizedMode;
            btn.classList.toggle('active', isActive);
            btn.setAttribute('aria-pressed', isActive ? 'true' : 'false');
        });

        // Update visibility of resource containers
        document.querySelectorAll('[data-view]').forEach(function(container) {
            const view = container.getAttribute('data-view');
            if (view === normalizedMode) {
                container.style.display = '';
            } else {
                container.style.display = 'none';
            }
        });

        document.body.setAttribute('data-view-mode', normalizedMode);
        // Save preference
        try { localStorage.setItem(storageKey, normalizedMode); } catch {}
        window.dispatchEvent(new CustomEvent('kairos:viewmodechange', {
            detail: { mode: normalizedMode }
        }));
        applyResourceStatusFilter();
    }

    // Set initial view mode: user preference wins; otherwise use server-provided initial mode.
    const hasSavedMode = savedViewMode && availableModes.indexOf(savedViewMode) !== -1;
    const preferredInitialMode = hasSavedMode ? savedViewMode : initialViewMode;
    setViewMode(normalizeViewMode(preferredInitialMode));

    // Add click listeners to buttons
    buttons.forEach(function(button) {
        button.addEventListener('click', function() {
            const mode = button.getAttribute('data-view-mode');
            setViewMode(mode);
        });
    });
}

function isGroupsViewActive() {
    const activeButton = document.querySelector('[data-role="view-mode-switcher"] .view-mode-btn.active[data-view-mode]');
    if (!activeButton) {
        return false;
    }
    const activeMode = activeButton.getAttribute('data-view-mode');
    return activeMode === 'grouplog';
}

function initializeResourceCardLinks() {
    const cards = document.querySelectorAll('.resource-card[data-resource-url]');
    if (cards.length === 0) {
        return;
    }

    cards.forEach(function(card) {
        const url = card.getAttribute('data-resource-url');
        if (!url) {
            return;
        }

        card.setAttribute('role', 'link');
        card.setAttribute('tabindex', '0');

        card.addEventListener('click', function(event) {
            // Keep native behavior for explicit links/buttons inside the card.
            const interactive = event.target.closest('a, button, input, select, textarea, label');
            if (interactive) {
                return;
            }
            window.location.href = url;
        });

        card.addEventListener('keydown', function(event) {
            if (event.key === 'Enter' || event.key === ' ') {
                event.preventDefault();
                window.location.href = url;
            }
        });
    });
}

function initializeOutageSinceCounters() {
    const counters = document.querySelectorAll('[data-role="outage-since-counter"]');
    if (counters.length === 0) {
        return;
    }

    function formatElapsed(totalSeconds) {
        const safeSeconds = Math.max(0, totalSeconds);
        const days = Math.floor(safeSeconds / 86400);
        const hours = Math.floor((safeSeconds % 86400) / 3600);
        const minutes = Math.floor((safeSeconds % 3600) / 60);
        const seconds = safeSeconds % 60;

        if (days > 0) {
            return days + 'd ' + hours + 'h ' + minutes + 'm ' + seconds + 's';
        }
        if (hours > 0) {
            return hours + 'h ' + minutes + 'm ' + seconds + 's';
        }
        if (minutes > 0) {
            return minutes + 'm ' + seconds + 's';
        }
        return seconds + 's';
    }

    function parseStart(raw) {
        if (!raw) {
            return null;
        }
        return parseKairosDateTime(raw);
    }

    function refresh() {
        const now = Date.now();
        counters.forEach(function(counter) {
            if (!isElementViewable(counter)) {
                return;
            }
            const startRaw = counter.getAttribute('data-outage-start');
            const startDate = parseStart(startRaw);
            if (!startDate) {
                counter.textContent = '-';
                return;
            }
            const elapsedSeconds = Math.floor((now - startDate.getTime()) / 1000);
            counter.textContent = formatElapsed(elapsedSeconds);
        });
    }

    refresh();
    window.setInterval(refresh, 1000);
}

document.addEventListener('DOMContentLoaded', function() {
    applyTheme(detectPreferredTheme());
    initializeInstantCheckForm();
    initializeHelpPopovers();
    initializeResourceNameFilter();
    initializeSnapshotStatusFilters();
    syncGroupEmbedWidgetsToTheme();
    initializeGroupEmbedCopyButtons();
    initializeBoardInteractions();
    initializeViewModeSwitcher();
    initializeResourceCardLinks();
    initializeViewportAwareResourceState();
    initializeOutageSinceCounters();
    initializeTimelineLabels();
    initializeLatencyChartsFromDom();
    initResourceStatusStream();
    refreshAllGroupCounters();
});

function initializeInstantCheckForm() {
    const form = document.getElementById('instant-check-form');
    if (!form) {
        return;
    }

    let lastInstantCheckRequest = null;

    const submitButton = document.getElementById('instant-check-submit');
    const submitLabel = submitButton ? submitButton.querySelector('.instant-check-submit-label') : null;
    const submitLoading = submitButton ? submitButton.querySelector('.instant-check-submit-loading') : null;
    const trackButton = document.getElementById('instant-check-track-button');

    if (trackButton) {
        trackButton.addEventListener('click', function() {
            if (!lastInstantCheckRequest) {
                return;
            }

            const resourceTypeField = document.getElementById('resource-type');
            const resourceTargetField = document.getElementById('resource-target');
            const resourceNameField = document.getElementById('resource-name');
            const resourceSkipTlsField = document.getElementById('resource-skip-tls');

            if (resourceTypeField) {
                resourceTypeField.value = lastInstantCheckRequest.resourceType;
                resourceTypeField.dispatchEvent(new Event('change', { bubbles: true }));
            }
            if (resourceTargetField) {
                resourceTargetField.value = lastInstantCheckRequest.target;
            }
            if (resourceSkipTlsField) {
                resourceSkipTlsField.checked = !!lastInstantCheckRequest.skipTls;
            }
            if (resourceNameField && !resourceNameField.value) {
                resourceNameField.value = lastInstantCheckRequest.target;
            }

            window.KairosUI.dialog('instantCheckResultModal', false);
            window.KairosUI.dialog('publicResourceModal', true);
        });
    }

    function setLoadingState(loading) {
        if (!submitButton) {
            return;
        }
        submitButton.disabled = loading;
        if (submitLabel) {
            submitLabel.hidden = loading;
        }
        if (submitLoading) {
            submitLoading.hidden = !loading;
        }
    }

    form.addEventListener('submit', function(event) {
        event.preventDefault();

        const typeInput = document.getElementById('instant-check-type');
        const targetInput = document.getElementById('instant-check-target');
        const skipTlsInput = document.getElementById('instant-check-skip-tls');
        const target = targetInput ? targetInput.value.trim() : '';

        if (!typeInput || !targetInput || target.length === 0) {
            showInstantCheckResult({
                status: 'UNKNOWN',
                message: 'Please provide resource type and target.',
                errorCode: 'INVALID_INPUT'
            });
            return;
        }

        lastInstantCheckRequest = {
            resourceType: typeInput.value,
            target: target,
            skipTls: !!(skipTlsInput && skipTlsInput.checked)
        };

        const body = new URLSearchParams(new FormData(form));
        body.set('resourceType', typeInput.value);
        body.set('target', target);
        if (skipTlsInput && skipTlsInput.checked) {
            body.set('skipTLS', 'true');
        } else {
            body.delete('skipTLS');
        }

        setLoadingState(true);
        fetch('/instant-check', {
            method: 'POST',
            headers: {
                'Accept': 'application/json',
                'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8'
            },
            body: body.toString(),
            credentials: 'same-origin'
        })
            .then(function(response) {
                return response.json().catch(function() {
                    return {};
                }).then(function(payload) {
                    return { ok: response.ok, payload: payload };
                });
            })
            .then(function(result) {
                const payload = result.payload || {};
                showInstantCheckResult({
                    status: payload.status || 'UNKNOWN',
                    message: payload.message || (result.ok ? 'Check finished.' : 'Instant check failed.'),
                    errorCode: payload.errorCode || (result.ok ? '' : 'REQUEST_FAILED'),
                    latencyMs: payload.latencyMs
                });
            })
            .catch(function() {
                showInstantCheckResult({
                    status: 'UNKNOWN',
                    message: 'Network error while running instant check.',
                    errorCode: 'NETWORK_ERROR'
                });
            })
            .finally(function() {
                setLoadingState(false);
            });
    });
}

function showInstantCheckResult(result) {
    const status = String(result.status || 'UNKNOWN').toUpperCase();
    const iconWrap = document.getElementById('instant-check-result-icon');
    const statusElement = document.getElementById('instant-check-result-status');
    const summaryElement = document.getElementById('instant-check-result-summary');
    const latencyElement = document.getElementById('instant-check-result-latency');
    const messageWrapElement = document.querySelector('.instant-check-result-message-wrap');
    const messageElement = document.getElementById('instant-check-result-message');
    const codeElement = document.getElementById('instant-check-result-code');
    const timeElement = document.getElementById('instant-check-result-time');

    if (!iconWrap || !statusElement || !messageElement || !codeElement) {
        return;
    }

    iconWrap.classList.remove('status-available', 'status-not-available', 'status-unknown');

    if (status === 'AVAILABLE') {
        iconWrap.classList.add('status-available');
        iconWrap.innerHTML = '<i class="" data-icon="circle-check" aria-hidden="true"></i>';
    } else if (status === 'NOT_AVAILABLE') {
        iconWrap.classList.add('status-not-available');
        iconWrap.innerHTML = '<i class="" data-icon="octagon-alert" aria-hidden="true"></i>';
    } else {
        iconWrap.classList.add('status-unknown');
        iconWrap.innerHTML = '<i class="" data-icon="circle-help" aria-hidden="true"></i>';
    }

    statusElement.textContent = status;
    if (summaryElement) {
        summaryElement.textContent = status === 'AVAILABLE'
            ? 'Target is reachable.'
            : (status === 'NOT_AVAILABLE' ? 'Target check failed.' : 'Result is inconclusive.');
    }
    const shouldShowMessage = status !== 'AVAILABLE' && !!(result.message && String(result.message).trim());
    if (messageWrapElement) {
        messageWrapElement.hidden = !shouldShowMessage;
    }
    messageElement.textContent = shouldShowMessage ? String(result.message).trim() : '';
    codeElement.textContent = result.errorCode ? result.errorCode : '-';

    if (latencyElement) {
        latencyElement.textContent = result.latencyMs !== undefined && result.latencyMs !== null
            ? (result.latencyMs + ' ms')
            : '-';
    }

    if (timeElement) {
        timeElement.textContent = formatDateTimeSeconds(new Date());
    }

    window.KairosUI.icons();
    window.KairosUI.dialog('instantCheckResultModal', true);
}

function initializeHelpPopovers() {
    window.KairosUI.help();
}

function applyModeToEmbedSrc(baseSrc, mode) {
    if (!baseSrc) {
        return '';
    }
    const url = new URL(baseSrc, window.location.origin);
    url.searchParams.set('mode', mode === 'light' ? 'light' : 'dark');
    return url.pathname + url.search;
}

function syncGroupEmbedWidgetsToTheme() {
    const theme = detectPreferredTheme();
    const mode = theme === 'light' ? 'light' : 'dark';

    document.querySelectorAll('.group-embed-preview[data-embed-base-src]').forEach(function(iframe) {
        const baseSrc = iframe.getAttribute('data-embed-base-src');
        const themedSrc = applyModeToEmbedSrc(baseSrc, mode);
        if (!themedSrc) {
            return;
        }
        if (iframe.getAttribute('src') !== themedSrc) {
            iframe.setAttribute('src', themedSrc);
        }
    });

    document.querySelectorAll('[data-copy-group-embed="true"][data-embed-base-src]').forEach(function(button) {
        const baseSrc = button.getAttribute('data-embed-base-src');
        const themedSrc = applyModeToEmbedSrc(baseSrc, mode);
        if (themedSrc) {
            button.setAttribute('data-embed-src', themedSrc);
        }
    });

    document.querySelectorAll('.dashboard-embed-preview[data-embed-base-src]').forEach(function(iframe) {
        const baseSrc = iframe.getAttribute('data-embed-base-src');
        const themedSrc = applyModeToEmbedSrc(baseSrc, mode);
        if (!themedSrc) {
            return;
        }
        if (iframe.getAttribute('src') !== themedSrc) {
            iframe.setAttribute('src', themedSrc);
        }
    });

    document.querySelectorAll('[data-copy-dashboard-embed="true"][data-embed-base-src]').forEach(function(button) {
        const baseSrc = button.getAttribute('data-embed-base-src');
        const themedSrc = applyModeToEmbedSrc(baseSrc, mode);
        if (themedSrc) {
            button.setAttribute('data-embed-src', themedSrc);
        }
    });
}

window.addEventListener('kairos:themechange', function() {
    syncGroupEmbedWidgetsToTheme();
});

function initializeGroupEmbedCopyButtons() {
    const buttons = document.querySelectorAll('[data-copy-group-embed="true"],[data-copy-dashboard-embed="true"]');
    if (buttons.length === 0) {
        return;
    }

    buttons.forEach(function(button) {
        button.addEventListener('click', function(event) {
            event.preventDefault();
            event.stopPropagation();

            const embedSrc = button.getAttribute('data-embed-src');
            if (!embedSrc) {
                return;
            }

            const absoluteSrc = new URL(embedSrc, window.location.origin).toString();
            const snippet = [
                '<div class="kairos-status-embed" style="display:inline-block;"></div>',
                '<script>',
                '(function(){',
                '  var container = document.currentScript.previousElementSibling;',
                '  if (!container) { return; }',
                '  function normalizeHex(value) {',
                '    if (!value) { return ""; }',
                '    var raw = String(value).trim();',
                '    if (!raw) { return ""; }',
                '    var withHash = raw.charAt(0) === "#" ? raw : ("#" + raw);',
                '    return /^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$/.test(withHash) ? withHash : "";',
                '  }',
                '  function rgbToHex(colorValue) {',
                '    if (!colorValue) { return ""; }',
                '    var normalized = String(colorValue).trim().toLowerCase();',
                '    if (!normalized || normalized === "transparent") { return ""; }',
                '    if (normalized.charAt(0) === "#") { return normalizeHex(normalized); }',
                '    if (normalized.indexOf("rgb") !== 0) { return ""; }',
                '    var parts = normalized.replace("rgba(", "").replace("rgb(", "").replace(")", "").split(",").map(function(part) { return part.trim(); });',
                '    if (parts.length < 3) { return ""; }',
                '    if (parts.length >= 4 && parseFloat(parts[3]) === 0) { return ""; }',
                '    var rgb = [parseInt(parts[0], 10), parseInt(parts[1], 10), parseInt(parts[2], 10)];',
                '    if (rgb.some(function(value) { return Number.isNaN(value); })) { return ""; }',
                '    return "#" + rgb.map(function(value) {',
                '      var safe = Math.max(0, Math.min(255, value));',
                '      return safe.toString(16).padStart(2, "0");',
                '    }).join("");',
                '  }',
                '  function findAncestorBackgroundHex(startNode) {',
                '    var node = startNode;',
                '    while (node) {',
                '      var computed = window.getComputedStyle(node).backgroundColor;',
                '      var hex = rgbToHex(computed);',
                '      if (hex) { return hex; }',
                '      node = node.parentElement;',
                '    }',
                '    return "";',
                '  }',
                '  function findAncestorTextColorHex(startNode) {',
                '    var node = startNode;',
                '    while (node) {',
                '      var computed = window.getComputedStyle(node).color;',
                '      var hex = rgbToHex(computed);',
                '      if (hex) { return hex; }',
                '      node = node.parentElement;',
                '    }',
                '    return "";',
                '  }',
                '  var iframe = document.createElement("iframe");',
                '  iframe.title = "Kairos Service Status";',
                '  iframe.setAttribute("allowtransparency", "true");',
                '  iframe.width = "360";',
                '  iframe.height = "56";',
                '  iframe.loading = "lazy";',
                '  iframe.style.border = "0";',
                '  iframe.style.overflow = "hidden";',
                '  iframe.style.background = "transparent";',
                '  var url = new URL(' + JSON.stringify(absoluteSrc) + ');',
                '  var detectedBg = findAncestorBackgroundHex(container);',
                '  if (detectedBg) { url.searchParams.set("bgColor", detectedBg); }',
                '  if (!url.searchParams.get("fontColor")) {',
                '    var detectedTextColor = findAncestorTextColorHex(container);',
                '    if (detectedTextColor) { url.searchParams.set("fontColor", detectedTextColor); }',
                '  }',
                '  iframe.src = url.toString();',
                '  container.appendChild(iframe);',
                '})();',
                '<\/script>'
            ].join('\n');

            navigator.clipboard.writeText(snippet).then(function() {
                const icon = button.querySelector('[data-icon]');
                if (!icon) {
                    return;
                }
                icon.dataset.icon = 'check';
                window.KairosUI.icons();
                window.setTimeout(function() {
                    icon.dataset.icon = 'clipboard';
                    window.KairosUI.icons();
                }, 1400);
            });
        });
    });
}

function initResourceStatusStream() {
    const hasLiveResourceView = document.querySelector('.resource-row[data-resource-id], .resource-detail[data-resource-id], .board-view [data-resource-id]');
    if (!hasLiveResourceView) {
        return;
    }

    const preferPollingOverSse = false;

    const rangeControls = document.querySelector('[data-role="timeline-range-controls"]');
    const rangeButtons = rangeControls ? rangeControls.querySelectorAll('[data-timeline-hours], [data-timeline-minutes]') : [];
    const rangePicker = document.querySelector('[data-role="range-picker"]');
    const rangeLabel = document.querySelector('[data-role="timeline-range-label"]');
    const rangeStartLabels = document.querySelectorAll('[data-role="timeline-range-start"]');
    const loadingIndicator = document.querySelector('[data-role="timeline-loading-indicator"]');
    const cardsLoadingIndicator = document.querySelector('[data-role="cards-loading-indicator"]');
    const hasRangeSelector = rangeButtons.length > 0;
    const pollIntervalMs = 10000;
    const progressiveRenderDelayMs = 15;
    let pollingStarted = false;
    let currentRangeMinutes = 1440;
    let activeSnapshotRenderId = 0;

    markResourceContainersLoading();

    function isCardsViewActive() {
        const visibleCardsContainer = document.querySelector('[data-view="cards"]:not([style*="display: none"])');
        return !!visibleCardsContainer;
    }

    function isContainerInViewport(container) {
        return isElementViewable(container);
    }

    function markResourceContainersLoading() {
        document.querySelectorAll('.resource-row[data-resource-id], .resource-detail[data-resource-id], [data-view="cards"] [data-resource-id], .board-view [data-resource-id]')
            .forEach(function(container) {
                const shouldAnimateLoading = isContainerInViewport(container);
                container.classList.toggle('resource-loading', shouldAnimateLoading);
                setRowChecking(container, shouldAnimateLoading);
            });
    }

    function clearResourceLoadingStates() {
        document.querySelectorAll('.resource-loading').forEach(function(container) {
            container.classList.remove('resource-loading');
            setRowChecking(container, false);
        });
    }

    function hasLoadingResourceContainers() {
        return document.querySelector('.resource-loading') !== null;
    }

    function renderSnapshotSequentially(updates, renderId) {
        return updates.reduce(function(chain, update) {
            return chain.then(function() {
                if (renderId !== activeSnapshotRenderId) {
                    return;
                }

                updateResourceRow(update);

                return waitForNextRenderStep(progressiveRenderDelayMs);
            });
        }, Promise.resolve()).then(function() {
            if (renderId !== activeSnapshotRenderId) {
                return;
            }

            clearResourceLoadingStates();
        });
    }

    function applySnapshot(updates) {
        if (!Array.isArray(updates)) {
            return Promise.resolve();
        }

        if (updates.length === 0) {
            clearResourceLoadingStates();
            updateSnapshotCounts(updates);
            return Promise.resolve();
        }

        if (!hasLoadingResourceContainers()) {
            updates.forEach(updateResourceRow);
            updateSnapshotCounts(updates);
            return Promise.resolve();
        }

        activeSnapshotRenderId += 1;
        return renderSnapshotSequentially(updates, activeSnapshotRenderId)
            .then(function() {
                updateSnapshotCounts(updates);
            });
    }

    function buttonMinutes(button) {
        const minutes = Number(button.getAttribute('data-timeline-minutes'));
        if (Number.isFinite(minutes) && minutes > 0) {
            return minutes;
        }
        const hours = Number(button.getAttribute('data-timeline-hours'));
        return Number.isFinite(hours) && hours > 0 ? hours * 60 : 1440;
    }

    function formatRangeLabel(minutes) {
        return 'Last ' + describeRange(minutes);
    }

    function applyRangeLabel(minutes) {
        if (!rangeLabel) {
            return;
        }
        rangeLabel.textContent = formatRangeLabel(minutes);

        const startDateTime = calculateStartDateTime(minutes / 60);
        const startLabel = formatDateTime(startDateTime);
        const endLabel = formatDateTime(new Date());
        
        rangeStartLabels.forEach(function(labelElement) {
            labelElement.textContent = startLabel;
            labelElement.setAttribute('title', 'Start: ' + startLabel);
        });
        
        const endLabels = document.querySelectorAll('.timeline-label-end');
        endLabels.forEach(function(labelElement) {
            labelElement.textContent = endLabel;
            labelElement.setAttribute('title', 'End: ' + endLabel);
        });
    }

    function setTimelineLoading(loading) {
        const cardsActive = isCardsViewActive();
        if (loadingIndicator) {
            loadingIndicator.hidden = !loading || cardsActive;
        }
        if (cardsLoadingIndicator) {
            cardsLoadingIndicator.hidden = !loading || !cardsActive;
        }
        rangeButtons.forEach(function(button) {
            button.disabled = loading;
        });
    }

    function setSelectedRange(minutes) {
        currentRangeMinutes = minutes;
        let matchedPreset = false;
        rangeButtons.forEach(function(button) {
            if (button.hasAttribute('data-role')) { return; }
            const isActive = buttonMinutes(button) === minutes;
            matchedPreset = matchedPreset || isActive;
            button.classList.toggle('active', isActive);
            button.setAttribute('aria-pressed', isActive ? 'true' : 'false');
        });
        if (rangePicker) {
            const toggle = rangePicker.querySelector('[data-role="range-custom-toggle"]');
            const toggleLabel = rangePicker.querySelector('[data-role="range-custom-label"]');
            if (toggle) {
                toggle.classList.toggle('active', !matchedPreset);
                toggle.setAttribute('aria-pressed', matchedPreset ? 'false' : 'true');
            }
            if (toggleLabel) {
                toggleLabel.textContent = matchedPreset ? 'Custom' : shortRange(minutes);
            }
            try { localStorage.setItem(rangePicker.getAttribute('data-range-storage-key') || 'range', String(minutes)); } catch {}
        }
        applyRangeLabel(minutes);
        applyRangeToBoardViews(minutes);
    }

    function collectUniqueResourceIds() {
        const ids = new Set();
        document.querySelectorAll('[data-resource-id]').forEach(function(container) {
            const rawId = container.getAttribute('data-resource-id');
            if (!rawId) {
                return;
            }
            ids.add(rawId);
        });
        return Array.from(ids);
    }

    function buildSnapshotUrl() {
        const includeTimeline = !isGroupsViewActive();
        return '/api/resources/status-updates?minutes=' + encodeURIComponent(String(currentRangeMinutes))
            + '&includeTimeline=' + encodeURIComponent(String(includeTimeline));
    }

    function fetchSnapshot(options) {
        const showLoading = options && options.showLoading === true;
        const shouldShowLoading = showLoading || isCardsViewActive();
        const isInitialRender = hasLoadingResourceContainers();
        const shouldMarkResourcesLoading = isInitialRender || showLoading;
        const requestRenderId = activeSnapshotRenderId + 1;
        const resourceIds = collectUniqueResourceIds();

        activeSnapshotRenderId = requestRenderId;
        if (shouldMarkResourcesLoading) {
            markResourceContainersLoading();
        }

        if (shouldShowLoading) {
            setTimelineLoading(true);
        }

        if (resourceIds.length === 0) {
            clearResourceLoadingStates();
            updateSnapshotCounts([]);
            return Promise.resolve().finally(function() {
                if (shouldShowLoading) {
                    setTimelineLoading(false);
                }
            });
        }

        const visibleResourceIds = new Set(resourceIds.map(function(id) {
            return String(id);
        }));

        return fetch(buildSnapshotUrl(), {
                method: 'GET',
                headers: {
                    'Accept': 'application/json'
                },
                cache: 'no-store'
            })
                .then(function(response) {
                    if (!response.ok) {
                        throw new Error('Polling failed with status ' + response.status);
                    }
                    return response.json();
                })
                .then(function(payload) {
                    if (requestRenderId !== activeSnapshotRenderId) {
                        return;
                    }

                    const updates = Array.isArray(payload)
                        ? payload.filter(function(update) {
                            return update && update.resourceId != null
                                && visibleResourceIds.has(String(update.resourceId));
                        })
                        : [];

                    if (isInitialRender) {
                        return renderSnapshotSequentially(updates, requestRenderId)
                            .then(function() {
                                if (requestRenderId !== activeSnapshotRenderId) {
                                    return;
                                }
                                updateSnapshotCounts(updates);
                            });
                    }

                    updates.forEach(updateResourceRow);
                    clearResourceLoadingStates();
                    updateSnapshotCounts(updates);
            })
            .catch(function() {
                // Retry on next interval.
            })
            .finally(function() {
                if (shouldShowLoading) {
                    setTimelineLoading(false);
                }
            });
    }

    function startHttpPolling() {
        if (pollingStarted) {
            return;
        }
        pollingStarted = true;

        const fetchSnapshot = function() {
            fetchSnapshotWithOptionalLoading(false);
        };

        fetchSnapshot();
        window.setInterval(fetchSnapshot, pollIntervalMs);
    }

    function fetchSnapshotWithOptionalLoading(showLoading) {
        fetchSnapshot({ showLoading: showLoading });
    }

    if (hasRangeSelector) {
        const preselected = Array.prototype.find.call(rangeButtons, function(button) {
            return button.classList.contains('active') && !button.hasAttribute('data-role');
        });
        let initialMinutes = preselected ? buttonMinutes(preselected) : 1440;
        if (rangePicker) {
            let stored = null;
            try { stored = Number(localStorage.getItem(rangePicker.getAttribute('data-range-storage-key') || 'range')); } catch {}
            if (Number.isInteger(stored) && stored >= MIN_RANGE_MINUTES && stored <= MAX_RANGE_MINUTES) {
                initialMinutes = stored;
            }
        }
        setSelectedRange(initialMinutes);
    } else {
        // Initialize timeline labels with default 24h range if no range selector
        const startLabels = document.querySelectorAll('[data-role="timeline-range-start"]');
        const now = new Date();
        const start = calculateStartDateTime(24);
        const startLabel = formatDateTime(start);
        const endLabel = formatDateTime(now);
        
        startLabels.forEach(function(labelElement) {
            labelElement.textContent = startLabel;
            labelElement.setAttribute('title', 'Start: ' + startLabel);
        });
        
        const endLabels = document.querySelectorAll('.timeline-label-end');
        endLabels.forEach(function(labelElement) {
            labelElement.textContent = endLabel;
            labelElement.setAttribute('title', 'End: ' + endLabel);
        });
    }

    function applyRange(minutes) {
        if (minutes === currentRangeMinutes) {
            return;
        }
        setSelectedRange(minutes);
        fetchSnapshotWithOptionalLoading(true);
    }

    const customPanel = rangePicker ? rangePicker.querySelector('[data-role="range-custom-panel"]') : null;
    const customToggle = rangePicker ? rangePicker.querySelector('[data-role="range-custom-toggle"]') : null;

    function closeCustomPanel(returnFocus) {
        if (!customPanel || customPanel.hidden) { return; }
        customPanel.hidden = true;
        customToggle.setAttribute('aria-expanded', 'false');
        if (returnFocus) { customToggle.focus(); }
    }

    function openCustomPanel() {
        const valueInput = customPanel.querySelector('[data-role="range-custom-value"]');
        const unitSelect = customPanel.querySelector('[data-role="range-custom-unit"]');
        // Start from the range that is showing now, in the largest unit that divides it evenly.
        const unit = currentRangeMinutes % 1440 === 0 ? 1440 : (currentRangeMinutes % 60 === 0 ? 60 : 1);
        valueInput.value = String(currentRangeMinutes / unit);
        unitSelect.value = String(unit);
        customPanel.querySelector('[data-role="range-custom-hint"]').textContent = RANGE_HINT;
        customPanel.classList.remove('is-invalid');
        customPanel.hidden = false;
        customToggle.setAttribute('aria-expanded', 'true');
        valueInput.focus();
        valueInput.select();
    }

    rangeButtons.forEach(function(button) {
        if (button.hasAttribute('data-role')) { return; }
        button.addEventListener('click', function() {
            closeCustomPanel(false);
            applyRange(buttonMinutes(button));
        });
    });

    if (customPanel && customToggle) {
        customToggle.addEventListener('click', function() {
            if (customPanel.hidden) { openCustomPanel(); } else { closeCustomPanel(true); }
        });
        customPanel.addEventListener('submit', function(event) {
            event.preventDefault();
            const valueInput = customPanel.querySelector('[data-role="range-custom-value"]');
            const hint = customPanel.querySelector('[data-role="range-custom-hint"]');
            const minutes = Math.round(Number(valueInput.value) * Number(customPanel.querySelector('[data-role="range-custom-unit"]').value));
            if (!Number.isFinite(minutes) || minutes < MIN_RANGE_MINUTES || minutes > MAX_RANGE_MINUTES) {
                customPanel.classList.add('is-invalid');
                hint.textContent = minutes > MAX_RANGE_MINUTES
                    ? 'That is longer than 90 days. Try a shorter range.'
                    : 'The shortest range is 5 minutes.';
                valueInput.focus();
                return;
            }
            closeCustomPanel(true);
            applyRange(minutes);
        });
        customPanel.querySelector('[data-role="range-custom-cancel"]').addEventListener('click', function() { closeCustomPanel(true); });
        customPanel.addEventListener('keydown', function(event) {
            if (event.key === 'Escape') { event.stopPropagation(); closeCustomPanel(true); }
        });
        customPanel.addEventListener('input', function() {
            customPanel.classList.remove('is-invalid');
            customPanel.querySelector('[data-role="range-custom-hint"]').textContent = RANGE_HINT;
        });
        document.addEventListener('click', function(event) {
            if (!customPanel.hidden && !rangePicker.contains(event.target)) { closeCustomPanel(false); }
        });
    }

    window.addEventListener('kairos:viewmodechange', function(event) {
        const mode = event && event.detail ? event.detail.mode : null;
        if (mode === 'grouplog') {
            fetchSnapshotWithOptionalLoading(false);
            return;
        }
        fetchSnapshotWithOptionalLoading(true);
    });

    if (preferPollingOverSse || typeof EventSource === 'undefined') {
        startHttpPolling();
        return;
    }

    const eventSource = new EventSource('/api/resources/stream');

    eventSource.onopen = function() {
        fetchSnapshotWithOptionalLoading(false);
    };

    eventSource.addEventListener('resource-update', function(event) {
        const update = parseUpdatePayload(event.data);
        if (!update) {
            return;
        }
        if (currentRangeMinutes === 1440) {
            updateResourceView(update);
            return;
        }
        // Pushed updates carry the last 24 hours; refetch this resource for the range on screen.
        const requestedRange = currentRangeMinutes;
        fetch('/api/resources/' + encodeURIComponent(update.resourceId) + '/status-update?minutes=' + requestedRange
                + '&includeTimeline=' + encodeURIComponent(String(!isGroupsViewActive())), { headers: { 'Accept': 'application/json' }, cache: 'no-store' })
            .then(function(resp) { return resp.ok ? resp.json() : null; })
            .then(function(ranged) {
                if (requestedRange === currentRangeMinutes) { updateResourceView(ranged || update); }
            })
            .catch(function() { updateResourceView(update); });
    });

    eventSource.addEventListener('resource-checking', function(event) {
        const checking = parseUpdatePayload(event.data);
        if (!checking || checking.resourceId === undefined || checking.resourceId === null) {
            return;
        }
        setResourceChecking(checking.resourceId, true);
    });

    eventSource.onerror = function() {
        eventSource.close();
        startHttpPolling();
    };

    // Do not wait for the initial SSE snapshot before painting timelines.
    fetchSnapshotWithOptionalLoading(true);
}

function parseUpdatePayload(raw) {
    try {
        return JSON.parse(raw);
    } catch (error) {
        return null;
    }
}

var activeResourceStatusFilter = 'all';
var activeResourceNameFilter = '';
var resourceViewRecomputeScheduled = false;

function scheduleResourceViewRecompute() {
    if (resourceViewRecomputeScheduled) {
        return;
    }

    resourceViewRecomputeScheduled = true;
    window.requestAnimationFrame(function() {
        resourceViewRecomputeScheduled = false;
        updateSnapshotCounts();
        applyResourceStatusFilter();
        refreshAllGroupCounters();
    });
}

function normalizeResourceFilterStatus(filter) {
    if (filter === 'available' || filter === 'not-available' || filter === 'unknown') {
        return filter;
    }
    return 'all';
}

function normalizeResourceNameFilter(value) {
    if (typeof value !== 'string') {
        return '';
    }
    return value.trim().toLowerCase();
}

function resolveResourceContainerName(container) {
    if (!container) {
        return '';
    }

    const directName = container.getAttribute('data-resource-name');
    if (typeof directName === 'string' && directName.trim().length > 0) {
        return directName.trim().toLowerCase();
    }

    const nameElement = container.querySelector('.ui-card-title, a.font-semibold, .font-semibold');
    if (!nameElement || typeof nameElement.textContent !== 'string') {
        return '';
    }

    return nameElement.textContent.trim().toLowerCase();
}

function initializeResourceNameFilter() {
    const input = document.querySelector('[data-role="resource-name-filter"]');
    if (!input) {
        return;
    }

    input.addEventListener('input', function() {
        activeResourceNameFilter = normalizeResourceNameFilter(input.value);
        applyResourceStatusFilter();
    });

    input.addEventListener('keydown', function(event) {
        if (event.key === 'Escape' && input.value.length > 0) {
            input.value = '';
            activeResourceNameFilter = '';
            applyResourceStatusFilter();
        }
    });
}

function applyResourceStatusFilter() {
    const statusFilter = normalizeResourceFilterStatus(activeResourceStatusFilter);
    const nameFilter = normalizeResourceNameFilter(activeResourceNameFilter);
    const resourceContainers = document.querySelectorAll('[data-resource-id][data-group-id]');

    if (resourceContainers.length === 0) {
        return;
    }

    resourceContainers.forEach(function(container) {
        const resourceStatus = normalizeStatus(container.getAttribute('data-resource-status'));
        const resourceName = resolveResourceContainerName(container);
        const matchesStatus = statusFilter === 'all' || resourceStatus === statusFilter;
        const matchesName = nameFilter.length === 0 || resourceName.includes(nameFilter);
        const matches = matchesStatus && matchesName;
        container.hidden = !matches;
    });

    const emptyNote = document.querySelector('[data-role="filter-empty"]');
    if (emptyNote) {
        emptyNote.hidden = document.querySelector('[data-resource-id][data-group-id]:not([hidden])') !== null;
        const resetButton = emptyNote.querySelector('[data-role="filter-reset"]');
        if (resetButton && !resetButton.dataset.bound) {
            resetButton.dataset.bound = 'true';
            resetButton.addEventListener('click', function() {
                const input = document.querySelector('[data-role="resource-name-filter"]');
                if (input) { input.value = ''; }
                activeResourceNameFilter = '';
                activeResourceStatusFilter = 'all';
                updateSnapshotFilterUi();
                applyResourceStatusFilter();
            });
        }
    }

    const visibleRowGroupIds = new Set();
    document.querySelectorAll('.resource-row[data-group-id]:not([hidden])').forEach(function(row) {
        groupPathIds(row).forEach(function(groupId) { visibleRowGroupIds.add(groupId); });
    });

    const visibleCardGroupIds = new Set();
    document.querySelectorAll('[data-view="cards"] [data-resource-id][data-group-id]:not([hidden])').forEach(function(card) {
        // Cards are listed per group (not nested), so only the card's own group counts here.
        const groupId = card.getAttribute('data-group-id');
        if (groupId) {
            visibleCardGroupIds.add(groupId);
        }
    });

    const ungroupedTimelinePanel = document.querySelector('.resource-panel');
    if (ungroupedTimelinePanel) {
        const visibleRows = ungroupedTimelinePanel.querySelector('.resource-row[data-resource-id]:not([hidden])');
        ungroupedTimelinePanel.hidden = !visibleRows;
    }

    const ungroupedCardsGrid = document.querySelector('.resource-cards-grid-ungrouped');
    if (ungroupedCardsGrid) {
        const visibleCards = ungroupedCardsGrid.querySelector('[data-resource-id]:not([hidden])');
        ungroupedCardsGrid.hidden = !visibleCards;
    }

    document.querySelectorAll('.board-view .bv-group[data-group-id]').forEach(function(section) {
        section.hidden = section.querySelector('[data-resource-id]:not([hidden])') === null;
    });

    document.querySelectorAll('#groupedResourceAccordion .ui-accordion-item[data-group-id]').forEach(function(groupItem) {
        const groupId = groupItem.getAttribute('data-group-id');
        groupItem.hidden = !visibleRowGroupIds.has(groupId);
    });

    const groupedAccordion = document.querySelector('#groupedResourceAccordion');
    if (groupedAccordion) {
        const hasVisibleGroup = groupedAccordion.querySelector('.ui-accordion-item[data-group-id]:not([hidden])');
        groupedAccordion.hidden = !hasVisibleGroup;
    }

    const groupedHeaderList = document.querySelector('#groupedResourceHeaderList');
    if (groupedHeaderList) {
        groupedHeaderList.querySelectorAll('.group-header-only-item[data-group-id]').forEach(function(groupItem) {
            const groupId = groupItem.getAttribute('data-group-id');
            groupItem.hidden = !visibleRowGroupIds.has(groupId);
        });

        const hasVisibleHeaderGroup = groupedHeaderList.querySelector('.group-header-only-item[data-group-id]:not([hidden])');
        groupedHeaderList.hidden = !hasVisibleHeaderGroup;
    }

    document.querySelectorAll('.resource-cards-group[data-group-id]').forEach(function(groupContainer) {
        const groupId = groupContainer.getAttribute('data-group-id');
        groupContainer.hidden = !visibleCardGroupIds.has(groupId);
    });
}

function updateSnapshotFilterUi() {
    const filterButtons = document.querySelectorAll('[data-role="status-filter-container"] [data-status-filter]');
    if (filterButtons.length === 0) {
        return;
    }

    const activeFilter = normalizeResourceFilterStatus(activeResourceStatusFilter);
    filterButtons.forEach(function(button) {
        const buttonFilter = normalizeResourceFilterStatus(button.getAttribute('data-status-filter'));
        const isActive = buttonFilter === activeFilter;
        button.classList.toggle('active', isActive);
        button.setAttribute('aria-pressed', isActive ? 'true' : 'false');
    });
}

function initializeSnapshotStatusFilters() {
    const filterButtons = document.querySelectorAll('[data-role="status-filter-container"] [data-status-filter]');
    if (filterButtons.length === 0) {
        return;
    }

    filterButtons.forEach(function(button) {
        button.addEventListener('click', function() {
            activeResourceStatusFilter = normalizeResourceFilterStatus(button.getAttribute('data-status-filter'));
            updateSnapshotFilterUi();
            applyResourceStatusFilter();
        });

        button.addEventListener('keydown', function(event) {
            if (event.key === 'Enter' || event.key === ' ') {
                event.preventDefault();
                button.click();
            }
        });
    });

    updateSnapshotFilterUi();
    applyResourceStatusFilter();
}

function collectUniqueResourceStatuses() {
    const statusesByResourceId = new Map();
    const containers = document.querySelectorAll('[data-resource-id][data-group-id]');

    containers.forEach(function(container) {
        const resourceId = container.getAttribute('data-resource-id');
        if (!resourceId) {
            return;
        }

        const status = normalizeStatus(container.getAttribute('data-resource-status'));
        if (!statusesByResourceId.has(resourceId)) {
            statusesByResourceId.set(resourceId, status);
        }
    });

    return statusesByResourceId;
}

function updateResourceRow(update) {
    if (!update || update.resourceId === undefined || update.resourceId === null) {
        return;
    }

    const containers = findResourceContainers(update.resourceId);
    if (containers.length === 0) {
        return;
    }

    containers.forEach(function(container) {
        const normalizedStatus = normalizeStatus(update.currentStatus);
        container.setAttribute('data-resource-status', normalizedStatus);
        container.dataset.resourceChecking = 'false';
        setRowChecking(container, false);

        if (!isElementViewable(container)) {
            container._pendingResourceUpdate = update;
            container.classList.remove('resource-loading');
            return;
        }

        applyResourceUpdateToContainer(container, update);
    });

    scheduleResourceViewRecompute();
}

function applyResourceUpdateToContainer(container, update) {
    const normalizedStatus = normalizeStatus(update.currentStatus);
    container.setAttribute('data-resource-status', normalizedStatus);
    updateStatusDot(container, normalizedStatus);
    updateCardStatus(container, normalizedStatus);
    if (!isGroupsViewActive()) {
        updateTimeline(container, update.timelineBlocks);
        updateRecorderView(container, update.timelineBlocks);
    }
    updateLedgerRow(container, normalizedStatus, update.timelineBlocks);
    updateStatusWord(container, normalizedStatus);
    updateUptime(container, update.uptimePercentage);
    if (normalizedStatus === 'unknown') {
        container.querySelectorAll('.resource-uptime').forEach(function(el) { el.textContent = 'No data'; });
    }
    updateOutageBadge(container, update.activeOutageSince || null);
    if (!isGroupsViewActive()) {
        updateLatencyLabel(container, update.timelineBlocks);
    }
    container.classList.remove('resource-loading');
}

function updateResourceView(update) {
    updateResourceRow(update);
}

function setResourceChecking(resourceId, checking) {
    const containers = findResourceContainers(resourceId);
    if (containers.length === 0) {
        return;
    }

    containers.forEach(function(container) {
        container.dataset.resourceChecking = checking ? 'true' : 'false';
        if (!isElementViewable(container)) {
            setRowChecking(container, false);
            return;
        }
        setRowChecking(container, checking);
    });
}

function findResourceContainers(resourceId) {
    const selector = '.resource-row[data-resource-id="' + resourceId + '"]'
        + ', .resource-detail[data-resource-id="' + resourceId + '"]'
        + ', [data-resource-id="' + resourceId + '"]';
    return document.querySelectorAll(selector);
}

function setRowChecking(row, checking) {
    const dot = row.querySelector('[data-role="status-dot"]');
    if (!dot) {
        return;
    }
    dot.classList.toggle('status-checking', checking && isElementViewable(row));
}

function updateStatusDot(row, status) {
    const dot = row.querySelector('[data-role="status-dot"]');
    if (!dot) {
        return;
    }

    dot.classList.remove('status-available', 'status-not-available', 'status-unknown');
    dot.classList.add('status-' + normalizeStatus(status));
    dot.setAttribute('role', 'img');
    dot.setAttribute('aria-label', 'Status: ' + normalizeStatus(status).replaceAll('-', ' '));
    const panel = row.querySelector('[data-role="status-panel"]');
    if (panel && panel.dataset.maintenance !== 'true') {
        const st = normalizeStatus(status);
        panel.dataset.state = st;
        const label = panel.querySelector('[data-role="status-label"]');
        if (label) {
            label.textContent = st === 'available' ? 'Operational' : (st === 'not-available' ? 'Down' : 'Unknown');
        }
    }
}

function updateTimeline(row, timelineBlocks) {
    if (!Array.isArray(timelineBlocks)) {
        return;
    }

    const container = row.querySelector('.timeline-container');
    if (!container) {
        return;
    }

    const fragment = document.createDocumentFragment();
    timelineBlocks.forEach(function(block) {
        const status = normalizeStatus(resolveTimelineBlockStatus(block));
        const blockElement = document.createElement('span');
        blockElement.className = 'timeline-block ' + status;
        const latencyMs = resolveTimelineBlockLatency(block);
        const dnsLatencyMs = resolveTimelineBlockDnsLatency(block);
        const connectLatencyMs = resolveTimelineBlockConnectLatency(block);
        const tlsLatencyMs = resolveTimelineBlockTlsLatency(block);

        if (latencyMs !== null) {
            blockElement.dataset.latencyMs = String(latencyMs);
        }
        if (dnsLatencyMs !== null) {
            blockElement.dataset.dnsLatencyMs = String(dnsLatencyMs);
        }
        if (connectLatencyMs !== null) {
            blockElement.dataset.connectLatencyMs = String(connectLatencyMs);
        }
        if (tlsLatencyMs !== null) {
            blockElement.dataset.tlsLatencyMs = String(tlsLatencyMs);
        }

        blockElement.title = buildTimelineTooltip(status, resolveTimelineBlockTimestamp(block), block);
        fragment.appendChild(blockElement);
    });

    container.replaceChildren(fragment);
    // Skip chart re-render when the detail page is using fine-grained latency samples fetched
    // from the API; the SSE timeline blocks are coarser and should not overwrite that data.
    const latencyPanel = row.querySelector('[data-role="latency-panel"]');
    const usingSamplesMode = latencyPanel && latencyPanel._latencyRawSamples !== undefined;
    if (!usingSamplesMode) {
        renderLatencyChart(row, timelineBlocks);
    }
}

function resolveTimelineBlockStatus(block) {
    if (block && typeof block === 'object') {
        return block.status;
    }
    return block;
}

function resolveTimelineBlockTimestamp(block) {
    if (block && typeof block === 'object') {
        return block.timestamp;
    }
    return null;
}

function resolveTimelineBlockLatency(block) {
    if (block && typeof block === 'object') {
        return parseLatencyValue(block.latencyMs);
    }
    return null;
}

function resolveTimelineBlockDnsLatency(block) {
    if (block && typeof block === 'object') {
        return parseLatencyValue(block.dnsResolutionMs);
    }
    return null;
}

function resolveTimelineBlockConnectLatency(block) {
    if (block && typeof block === 'object') {
        return parseLatencyValue(block.connectMs);
    }
    return null;
}

function resolveTimelineBlockTlsLatency(block) {
    if (block && typeof block === 'object') {
        return parseLatencyValue(block.tlsHandshakeMs);
    }
    return null;
}

function parseLatencyValue(value) {
    if (typeof value === 'number' && Number.isFinite(value) && value >= 0) {
        return value;
    }
    if (typeof value === 'string' && value.trim() !== '') {
        const parsed = Number(value);
        if (Number.isFinite(parsed) && parsed >= 0) {
            return parsed;
        }
    }
    return null;
}

function buildTimelineTooltip(status, timestamp, block) {
    const normalizedStatus = normalizeStatus(status);
    const formattedTimestamp = formatTimelineTimestamp(timestamp);
    const latencyMs = resolveTimelineBlockLatency(block);
    const dnsLatencyMs = resolveTimelineBlockDnsLatency(block);
    const connectLatencyMs = resolveTimelineBlockConnectLatency(block);
    const tlsLatencyMs = resolveTimelineBlockTlsLatency(block);

    const lines = [];
    if (!formattedTimestamp) {
        lines.push(normalizedStatus);
    } else {
        lines.push(normalizedStatus + ' · ' + formattedTimestamp);
    }

    if (latencyMs !== null) {
        lines.push('Latency: ' + formatLatencyMs(latencyMs));
    }
    if (dnsLatencyMs !== null) {
        lines.push('DNS: ' + formatLatencyMs(dnsLatencyMs));
    }
    if (connectLatencyMs !== null) {
        lines.push('Connect: ' + formatLatencyMs(connectLatencyMs));
    }
    if (tlsLatencyMs !== null) {
        lines.push('TLS: ' + formatLatencyMs(tlsLatencyMs));
    }

    return lines.join('\n');
}

function formatLatencyMs(value) {
    return Math.round(value) + ' ms';
}

function formatTimelineTimestamp(timestamp) {
    if (typeof timestamp !== 'string' || timestamp.length === 0) {
        return null;
    }

    const parsed = parseKairosDateTime(timestamp);
    if (!parsed) {
        return timestamp;
    }

    return formatDateTimeSeconds(parsed);
}

function updateCardStatus(row, status) {
    var card = row.querySelector('.resource-card');
    if (!card) {
        return;
    }
    var normalized = normalizeStatus(status);
    card.classList.remove('status-available', 'status-not-available', 'status-unknown');
    card.classList.add('status-' + normalized);
    var stateLabel = row.querySelector('[data-role="card-status"]');
    if (stateLabel) {
        stateLabel.textContent = normalized === 'available' ? 'Up' : (normalized === 'not-available' ? 'Down' : 'Unknown');
    }
}

function updateOutageBadge(row, activeOutageSince) {
    var badge = row.querySelector('[data-role="outage-badge"]');
    if (!badge) {
        return;
    }
    if (activeOutageSince) {
        var counter = badge.querySelector('[data-role="outage-since-counter"]');
        if (counter) {
            counter.setAttribute('data-outage-start', activeOutageSince);
        }
        badge.removeAttribute('hidden');
    } else {
        badge.setAttribute('hidden', '');
    }
}

function updateSnapshotCounts() {
    const statusesByResourceId = collectUniqueResourceStatuses();
    var available = 0, down = 0, unknown = 0;
    statusesByResourceId.forEach(function(s) {
        if (s === 'available') { available++; }
        else if (s === 'not-available') { down++; }
        else { unknown++; }
    });
    var el;
    el = document.querySelector('[data-role="snapshot-available"]');
    if (el) { el.textContent = String(available); }
    el = document.querySelector('[data-role="snapshot-down"]');
    if (el) { el.textContent = String(down); }
    el = document.querySelector('[data-role="snapshot-unknown"]');
    if (el) { el.textContent = String(unknown); }

    el = document.querySelector('[data-role="snapshot-total"]');
    if (el) { el.textContent = String(statusesByResourceId.size); }

    updateBoardSummary(statusesByResourceId, available, down, unknown);
}

function updateBoardSummary(statusesByResourceId, available, down, unknown) {
    const board = document.querySelector('[data-role="board-summary"]');
    if (!board) { return; }
    const total = statusesByResourceId.size;
    const title = board.querySelector('[data-role="board-title"]');
    const sub = board.querySelector('[data-role="board-sub"]');
    if (!title || !sub) { return; }

    let state = 'unknown';
    let headline;
    sub.textContent = '';
    if (total === 0) {
        headline = 'No services monitored yet';
    } else if (down > 0) {
        state = 'not-available';
        headline = down === total ? 'All services are down'
            : (down === 1 ? '1 service is down' : down + ' services are down');
        const names = [];
        statusesByResourceId.forEach(function(status, id) {
            if (status !== 'not-available') { return; }
            const container = document.querySelector('[data-resource-id="' + id + '"][data-group-id]');
            const link = container ? container.querySelector('a.font-semibold, a.ui-card-title') : null;
            if (link) { names.push(link); }
        });
        names.slice(0, 4).forEach(function(link, index) {
            if (index > 0) { sub.appendChild(document.createTextNode(', ')); }
            const a = document.createElement('a');
            a.href = link.getAttribute('href');
            a.textContent = link.textContent.trim();
            sub.appendChild(a);
        });
        if (names.length > 4) { sub.appendChild(document.createTextNode(' and ' + (names.length - 4) + ' more')); }
        if (unknown > 0) { sub.appendChild(document.createTextNode(' \u00b7 ' + unknown + ' unknown')); }
    } else if (available === total) {
        state = 'available';
        headline = total === 1 ? 'The service is operational' : 'All services are operational';
        sub.textContent = total + (total === 1 ? ' service checked' : ' services checked') + ', no outages right now.';
    } else if (available === 0) {
        headline = 'Status is not known yet';
        sub.textContent = 'No check results have arrived for these services.';
    } else {
        state = 'available';
        headline = 'No outages right now';
        sub.textContent = available + ' up \u00b7 ' + unknown + ' without a recent result.';
    }
    title.textContent = headline;
    board.setAttribute('data-state', state);
}

function updateUptime(row, uptimePercentage) {
    const uptimeElement = row.querySelector('.resource-uptime');
    if (!uptimeElement || typeof uptimePercentage !== 'number') {
        return;
    }

    uptimeElement.textContent = formatAvailabilityPercentage(uptimePercentage);
}

function updateLatencyLabel(row, timelineBlocks) {
    const label = row.querySelector('[data-role="resource-latency"]');
    if (!label) { return; }
    const blocks = Array.isArray(timelineBlocks) ? timelineBlocks : [];
    const values = blocks
        .map(function(b) { return resolveTimelineBlockLatency(b); })
        .filter(function(v) { return v !== null; });
    if (values.length === 0) {
        label.textContent = '';
        return;
    }
    const latest = values[values.length - 1];
    const avg = Math.round(values.reduce(function(s, v) { return s + v; }, 0) / values.length);
    label.textContent = formatLatencyMs(latest) + ' avg ' + formatLatencyMs(avg);
}

function normalizeStatus(status) {
    if (status === 'available' || status === 'not-available' || status === 'unknown') {
        return status;
    }
    return 'unknown';
}

function fetchAndRenderLatencySamples(row, hours) {
    var resourceId = row.getAttribute('data-resource-id');
    if (!resourceId) { return; }
    fetch('/api/resources/' + encodeURIComponent(resourceId) + '/latency-samples?hours=' + encodeURIComponent(String(hours || 24)), {
        method: 'GET',
        headers: { 'Accept': 'application/json' },
        cache: 'no-store'
    })
    .then(function(resp) {
        if (!resp.ok) { throw new Error('HTTP ' + resp.status); }
        return resp.json();
    })
    .then(function(samples) {
        var panel = row.querySelector('[data-role="latency-panel"]');
        if (panel) {
            panel._latencyRawSamples = Array.isArray(samples) ? samples : [];
        }
        renderLatencyChart(row, panel ? panel._latencyRawSamples : []);
    })
    .catch(function() { /* chart stays as-is */ });
}

function downsampleLatency(samples, targetCount) {
    if (!Array.isArray(samples) || samples.length <= targetCount) { return samples; }
    var result = [];
    var groupSize = samples.length / targetCount;
    for (var i = 0; i < targetCount; i++) {
        var start = Math.floor(i * groupSize);
        var end = Math.min(samples.length, Math.floor((i + 1) * groupSize));
        if (start >= samples.length) { break; }
        var group = samples.slice(start, end);
        var sum = 0;
        for (var j = 0; j < group.length; j++) { sum += group[j].latencyMs; }
        var mid = group[Math.floor(group.length / 2)];
        result.push({
            latencyMs: Math.round(sum / group.length),
            checkedAt: mid.checkedAt || null,
            dnsResolutionMs: mid.dnsResolutionMs,
            connectMs: mid.connectMs,
            tlsHandshakeMs: mid.tlsHandshakeMs
        });
    }
    return result;
}

function initializeLatencyChartsFromDom() {
    const rows = document.querySelectorAll('.resource-detail[data-resource-id], .resource-row[data-resource-id]');
    rows.forEach(function(row) {
        if (!row.querySelector('[data-role="latency-chart"]')) {
            return;
        }
        const panel = row.querySelector('[data-role="latency-panel"]');
        if (panel) {
            initLatencyZoomControls(row, panel);
        }
        const wrapper = row.querySelector('[data-role="latency-chart-wrapper"]');
        if (wrapper) {
            initLatencyChartDrag(wrapper);
        }
        const svgEl = row.querySelector('[data-role="latency-chart"]');
        const tooltipEl = row.querySelector('[data-role="latency-tooltip"]');
        if (svgEl && tooltipEl && wrapper) {
            initLatencyTooltip(svgEl, tooltipEl, wrapper);
        }
        // Fetch for the currently active range
        var currentHours = 24;
        var activeBtn = document.querySelector('[data-role="timeline-range-controls"] .ui-btn.active[data-timeline-hours]');
        if (activeBtn) {
            currentHours = parseInt(activeBtn.getAttribute('data-timeline-hours'), 10) || 24;
        }
        fetchAndRenderLatencySamples(row, currentHours);
        // Re-fetch when the user switches range
        document.querySelectorAll('[data-role="timeline-range-controls"] [data-timeline-hours]').forEach(function(btn) {
            btn.addEventListener('click', function() {
                var hours = parseInt(btn.getAttribute('data-timeline-hours'), 10) || 24;
                fetchAndRenderLatencySamples(row, hours);
            });
        });
    });
}

function initLatencyTooltip(svg, tooltipEl, wrapper) {
    svg.addEventListener('mouseover', function(e) {
        if (!e.target.classList.contains('latency-dot')) {
            tooltipEl.hidden = true;
            return;
        }
        var samples = svg._latencySamples;
        if (!samples) { return; }
        var idx = parseInt(e.target.dataset.idx, 10);
        var sample = samples[idx];
        if (!sample) { return; }
        var svgRect = svg.getBoundingClientRect();
        var cx = parseFloat(e.target.getAttribute('cx'));
        var cy = parseFloat(e.target.getAttribute('cy'));
        var xPx = (cx / 900) * svgRect.width;
        var yPx = (cy / 180) * svgRect.height;
        tooltipEl.innerHTML = '';
        var valDiv = document.createElement('div');
        valDiv.className = 'latency-tooltip-value';
        valDiv.textContent = formatLatencyMs(sample.latencyMs);
        tooltipEl.appendChild(valDiv);
        if (sample.checkedAt) {
            var timeDiv = document.createElement('div');
            timeDiv.className = 'latency-tooltip-time';
            timeDiv.textContent = formatCheckedAtShort(sample.checkedAt);
            tooltipEl.appendChild(timeDiv);
        }
        tooltipEl.style.left = xPx + 'px';
        tooltipEl.style.top = yPx + 'px';
        tooltipEl.hidden = false;
    });
    svg.addEventListener('mouseleave', function() {
        tooltipEl.hidden = true;
    });
}

function initLatencyZoomControls(row, panel) {
    const zoomIn = panel.querySelector('[data-role="latency-zoom-in"]');
    const zoomOut = panel.querySelector('[data-role="latency-zoom-out"]');
    const zoomReset = panel.querySelector('[data-role="latency-zoom-reset"]');
    if (!zoomIn || !zoomOut || !zoomReset) { return; }

    panel.dataset.latencyZoom = '1';
    zoomOut.disabled = true;

    function applyZoom(newZoom) {
        const clamped = Math.max(1, Math.min(8, newZoom));
        panel.dataset.latencyZoom = String(clamped);
        zoomOut.disabled = clamped <= 1;
        zoomIn.disabled = clamped >= 8;
        renderLatencyChart(row, panel._latencyRawSamples || []);
    }

    zoomIn.addEventListener('click', function() {
        applyZoom(parseInt(panel.dataset.latencyZoom || '1', 10) * 2);
    });
    zoomOut.addEventListener('click', function() {
        applyZoom(Math.max(1, Math.round(parseInt(panel.dataset.latencyZoom || '1', 10) / 2)));
    });
    zoomReset.addEventListener('click', function() {
        applyZoom(1);
    });
}

function initLatencyChartDrag(wrapper) {
    let dragging = false;
    let startX = 0;
    let startScroll = 0;
    wrapper.addEventListener('mousedown', function(e) {
        if (e.target.closest('button')) { return; }
        dragging = true;
        startX = e.clientX;
        startScroll = wrapper.scrollLeft;
        wrapper.style.cursor = 'grabbing';
        e.preventDefault();
    });
    window.addEventListener('mousemove', function(e) {
        if (!dragging) { return; }
        wrapper.scrollLeft = startScroll - (e.clientX - startX);
    });
    window.addEventListener('mouseup', function() {
        if (dragging) {
            dragging = false;
            wrapper.style.cursor = '';
        }
    });
}

function renderLatencyChart(row, rawSamples) {
    const svg = row.querySelector('[data-role="latency-chart"]');
    const lineEl = row.querySelector('[data-role="latency-line"]');
    const areaEl = row.querySelector('[data-role="latency-area"]');
    const summary = row.querySelector('[data-role="latency-summary"]');
    const minLabel = row.querySelector('[data-role="latency-min"]');
    const maxLabel = row.querySelector('[data-role="latency-max"]');
    const timeAxisEl = row.querySelector('[data-role="latency-time-axis"]');

    if (!svg || !lineEl || !areaEl || !summary || !minLabel || !maxLabel) {
        return;
    }

    // Apply zoom: scale SVG width so the scroll wrapper can clip and scroll it.
    const panel = row.querySelector('[data-role="latency-panel"]');
    const zoomLevel = panel ? Math.max(1, parseInt(panel.dataset.latencyZoom || '1', 10)) : 1;

    // Downsample raw samples based on zoom: more zoom = more visible points
    const allSamples = (Array.isArray(rawSamples) ? rawSamples : [])
        .filter(function(s) { return s && s.latencyMs !== null && s.latencyMs !== undefined; });
    const targetPoints = 90 * zoomLevel;
    const samples = downsampleLatency(allSamples, targetPoints);
    const wrapper = row.querySelector('[data-role="latency-chart-wrapper"]');
    const containerWidth = wrapper ? wrapper.clientWidth : 0;
    const chartPxWidth = containerWidth > 0 ? containerWidth * zoomLevel : null;
    if (chartPxWidth) {
        svg.style.width = chartPxWidth + 'px';
        if (timeAxisEl) { timeAxisEl.style.width = chartPxWidth + 'px'; }
    } else {
        svg.style.width = '';
        if (timeAxisEl) { timeAxisEl.style.width = ''; }
    }

    if (samples.length === 0) {
        lineEl.setAttribute('d', '');
        areaEl.setAttribute('d', '');
        var dotsElClear = row.querySelector('[data-role="latency-dots"]');
        if (dotsElClear) { dotsElClear.innerHTML = ''; }
        svg._latencySamples = [];
        if (timeAxisEl) { timeAxisEl.innerHTML = ''; }
        renderLatencyLimit(row, svg, 0, 'none', false, 0, 1, 180, 10, 10, 900);
        summary.textContent = 'No latency samples yet';
        minLabel.textContent = '0 ms';
        maxLabel.textContent = '0 ms';
        return;
    }

    const values = samples.map(function(s) { return s.latencyMs; });
    const minValue = Math.min.apply(null, values);
    const maxValue = Math.max.apply(null, values);
    const latestValue = samples[samples.length - 1].latencyMs;
    const p95Value = percentile(values, 95);

    summary.textContent = 'Latest ' + formatLatencyMs(latestValue)
        + ' · p95 ' + formatLatencyMs(p95Value)
        + ' · ' + samples.length + ' samples';
    minLabel.textContent = formatLatencyMs(minValue);
    maxLabel.textContent = formatLatencyMs(maxValue);

    const svgW = 900;
    const chartH = 180;
    const topPad = 10;
    const botPad = 10;
    const xDen = Math.max(samples.length - 1, 1);

    let chartMin = minValue;
    let chartMax = maxValue;
    if (chartMax === chartMin) {
        chartMax = chartMin + 1;
    } else {
        const pad = Math.max((chartMax - chartMin) * 0.08, 1);
        chartMin = Math.max(0, chartMin - pad);
        chartMax = chartMax + pad;
    }

    // Latency threshold: keep it in view unless it is far above the samples (then only name it).
    const limit = latencyThresholdOf(row.querySelector('[data-role="latency-panel"]'));
    const limitStyle = limit === null ? 'none' : latencyThresholdStyle();
    let limitInRange = false;
    if (limitStyle !== 'none') {
        limitInRange = limit <= maxValue * 2.5 || limit <= chartMax;
        if (limitInRange && limit > chartMax) { chartMax = limit * 1.05; }
        if (limitInRange && limit < chartMin) { chartMin = Math.max(0, limit * 0.95); }
    }
    renderLatencyLimit(row, svg, limit, limitStyle, limitInRange, chartMin, chartMax, chartH, topPad, botPad, svgW);

    const points = samples.map(function(s, i) {
        const x = (i / xDen) * svgW;
        const norm = (s.latencyMs - chartMin) / (chartMax - chartMin);
        const y = chartH - botPad - norm * (chartH - topPad - botPad);
        return { x: x, y: y };
    });

    const linePath = points.map(function(p, i) {
        return (i === 0 ? 'M' : 'L') + p.x.toFixed(2) + ',' + p.y.toFixed(2);
    }).join(' ');
    lineEl.setAttribute('d', linePath);

    const areaPath = linePath
        + ' L' + points[points.length - 1].x.toFixed(2) + ',' + (chartH - botPad)
        + ' L' + points[0].x.toFixed(2) + ',' + (chartH - botPad) + ' Z';
    areaEl.setAttribute('d', areaPath);

    const dotsEl = row.querySelector('[data-role="latency-dots"]');
    if (dotsEl) {
        dotsEl.innerHTML = '';
        var svgNS = 'http://www.w3.org/2000/svg';
        points.forEach(function(p, i) {
            var circle = document.createElementNS(svgNS, 'circle');
            circle.setAttribute('cx', p.x.toFixed(2));
            circle.setAttribute('cy', p.y.toFixed(2));
            circle.setAttribute('r', '3.5');
            circle.setAttribute('class', limitStyle !== 'none' && samples[i].latencyMs > limit
                ? 'latency-dot latency-dot-slow' : 'latency-dot');
            circle.dataset.idx = String(i);
            dotsEl.appendChild(circle);
        });
    }
    svg._latencySamples = samples;

    // Time axis: HTML labels below the SVG (inside the scroll wrapper so they scroll together)
    if (timeAxisEl) {
        timeAxisEl.innerHTML = '';
        const hasTimestamps = samples.some(function(s) { return s.checkedAt !== null; });
        if (hasTimestamps) {
            const maxLabels = Math.min(7, samples.length);
            for (let i = 0; i < maxLabels; i++) {
                const sIdx = samples.length <= 1 ? 0 : Math.round(i * (samples.length - 1) / (maxLabels - 1));
                const sample = samples[Math.min(sIdx, samples.length - 1)];
                const leftPct = (sIdx / xDen) * 100;
                const timeStr = formatCheckedAtShort(sample.checkedAt);
                if (!timeStr) { continue; }
                const span = document.createElement('span');
                span.textContent = timeStr;
                span.style.left = leftPct.toFixed(2) + '%';
                if (i === 0) { span.classList.add('axis-label-first'); }
                if (i === maxLabels - 1) { span.classList.add('axis-label-last'); }
                timeAxisEl.appendChild(span);
            }
        }
    }
}

function renderLatencyLimit(row, svg, limit, style, inRange, chartMin, chartMax, chartH, topPad, botPad, svgW) {
    const SVG = 'http://www.w3.org/2000/svg';
    svg.querySelectorAll('[data-role="latency-limit"]').forEach(function(node) { node.remove(); });
    const label = row.querySelector('[data-role="latency-limit-label"]');
    if (label) {
        label.hidden = style === 'none';
        label.textContent = style === 'none' ? '' : 'Limit ' + formatLatencyMs(limit) + (inRange ? '' : ' (above the chart)');
    }
    if (style === 'none' || !inRange) { return; }
    const norm = (limit - chartMin) / (chartMax - chartMin);
    const y = chartH - botPad - norm * (chartH - topPad - botPad);
    const first = svg.querySelector('[data-role="latency-area"]');
    let node;
    if (style === 'background') {
        node = document.createElementNS(SVG, 'rect');
        node.setAttribute('x', '0');
        node.setAttribute('y', '0');
        node.setAttribute('width', String(svgW));
        node.setAttribute('height', String(Math.max(0, y)));
        node.setAttribute('class', 'latency-limit-zone');
    } else {
        node = document.createElementNS(SVG, 'line');
        node.setAttribute('x1', '0');
        node.setAttribute('x2', String(svgW));
        node.setAttribute('y1', String(y));
        node.setAttribute('y2', String(y));
        node.setAttribute('class', 'latency-limit-line');
    }
    node.setAttribute('data-role', 'latency-limit');
    svg.insertBefore(node, first);
}

function percentile(values, percentileRank) {
    if (!Array.isArray(values) || values.length === 0) {
        return 0;
    }
    const sorted = values.slice().sort(function(a, b) { return a - b; });
    const rank = Math.min(sorted.length - 1, Math.max(0, Math.ceil((percentileRank / 100) * sorted.length) - 1));
    return sorted[rank];
}

function formatCheckedAtShort(checkedAt) {
    if (!checkedAt) { return null; }
    // 'yyyy-MM-dd HH:mm:ss' -> 'HH:mm:ss'
    const spaceIdx = checkedAt.indexOf(' ');
    return spaceIdx >= 0 ? checkedAt.substring(spaceIdx + 1) : checkedAt;
}

// A row of a nested group carries data-group-path="<root id>,...,<own id>" so that it also counts
// towards every ancestor group. Without the attribute it only belongs to its own group.
function groupPathIds(element) {
    const path = element.getAttribute('data-group-path');
    if (path) {
        return path.split(',').filter(Boolean);
    }
    const groupId = element.getAttribute('data-group-id');
    return groupId ? [groupId] : [];
}

function refreshAllGroupCounters() {
    const groups = document.querySelectorAll('[data-group-id]');
    const uniqueGroupIds = new Set();
    const countsByGroup = new Map();

    const countedResources = new Set();
    document.querySelectorAll('[data-resource-id][data-group-id]').forEach(function(row) {
        const status = normalizeStatus(row.getAttribute('data-resource-status'));
        groupPathIds(row).forEach(function(groupId) {
            // The same resource is rendered once per view (and may sit in several subgroups of one
            // parent); count it once per group.
            const key = groupId + ':' + row.getAttribute('data-resource-id');
            if (countedResources.has(key)) {
                return;
            }
            countedResources.add(key);

            if (!countsByGroup.has(groupId)) {
                countsByGroup.set(groupId, {
                    available: 0,
                    'not-available': 0,
                    unknown: 0
                });
            }
            countsByGroup.get(groupId)[status] += 1;
        });
    });

    groups.forEach(function(element) {
        const groupId = element.getAttribute('data-group-id');
        if (groupId) {
            uniqueGroupIds.add(groupId);
        }
    });

    uniqueGroupIds.forEach(function(groupId) {
        const counts = countsByGroup.get(groupId) || {
            available: 0,
            'not-available': 0,
            unknown: 0
        };

        updateGroupCounterBadge(groupId, 'available', counts.available);
        updateGroupCounterBadge(groupId, 'not-available', counts['not-available']);
        updateGroupCounterBadge(groupId, 'unknown', counts.unknown);
        updateGroupIndicator(groupId, counts);
    });
}

function updateGroupCounterBadge(groupId, status, value) {
    const selector = '[data-group-counter="' + status + '"][data-group-id="' + groupId + '"]';
    const badges = document.querySelectorAll(selector);
    badges.forEach(function(badge) {
        badge.textContent = String(value);
        const chip = badge.closest('.count-chip');
        if (chip) {
            chip.classList.toggle('is-zero', Number(value) === 0);
        }
    });
}

function updateGroupIndicator(groupId, counts) {
    const indicators = document.querySelectorAll('[data-group-indicator="true"][data-group-id="' + groupId + '"]');
    if (indicators.length === 0) {
        return;
    }

    let overallStatus = 'unknown';
    if (counts['not-available'] > 0) {
        overallStatus = 'not-available';
    } else if (counts.available > 0) {
        overallStatus = 'available';
    }

    indicators.forEach(function(indicator) {
        indicator.classList.remove('status-available', 'status-not-available', 'status-unknown');
        indicator.classList.add('status-' + overallStatus);
    });

    const total = counts.available + counts['not-available'] + counts.unknown;
    if (total > 0) {
        document.querySelectorAll('.group-header-only-item[data-group-id="' + groupId + '"]').forEach(function(tile) {
            tile.style.setProperty('--up', String(counts.available / total * 100));
            tile.style.setProperty('--down', String(counts['not-available'] / total * 100));
            tile.setAttribute('data-state', overallStatus);
        });
    }
}

function getStatusFromDot(dot) {
    if (!dot) {
        return 'unknown';
    }
    if (dot.classList.contains('status-available')) {
        return 'available';
    }
    if (dot.classList.contains('status-not-available')) {
        return 'not-available';
    }
    return 'unknown';
}

Object.assign(window, { readThemeCookie, detectPreferredTheme, applyTheme, toggleDarkMode, getKairosTimeZone, getAvailabilityPercentageDecimals, formatAvailabilityPercentage, getZoneDateTimeParts, parseDateTimeParts, parseKairosDateTime, formatDateTime, formatDateTimeSeconds, calculateStartDateTime, initializeTimelineLabels, waitForNextRenderStep, isElementViewable, initializeViewportAwareResourceState, initializeViewModeSwitcher, isGroupsViewActive, initializeResourceCardLinks, initializeOutageSinceCounters, initializeInstantCheckForm, showInstantCheckResult, initializeHelpPopovers, applyModeToEmbedSrc, syncGroupEmbedWidgetsToTheme, initializeGroupEmbedCopyButtons, initResourceStatusStream, parseUpdatePayload, scheduleResourceViewRecompute, normalizeResourceFilterStatus, normalizeResourceNameFilter, resolveResourceContainerName, initializeResourceNameFilter, applyResourceStatusFilter, updateSnapshotFilterUi, initializeSnapshotStatusFilters, collectUniqueResourceStatuses, updateResourceRow, applyResourceUpdateToContainer, updateResourceView, setResourceChecking, findResourceContainers, setRowChecking, updateStatusDot, updateTimeline, resolveTimelineBlockStatus, resolveTimelineBlockTimestamp, resolveTimelineBlockLatency, resolveTimelineBlockDnsLatency, resolveTimelineBlockConnectLatency, resolveTimelineBlockTlsLatency, parseLatencyValue, buildTimelineTooltip, formatLatencyMs, formatTimelineTimestamp, updateCardStatus, updateOutageBadge, updateSnapshotCounts, updateUptime, updateLatencyLabel, normalizeStatus, fetchAndRenderLatencySamples, downsampleLatency, initializeLatencyChartsFromDom, initLatencyTooltip, initLatencyZoomControls, initLatencyChartDrag, renderLatencyChart, percentile, formatCheckedAtShort, refreshAllGroupCounters, updateGroupCounterBadge, updateGroupIndicator, getStatusFromDot });
