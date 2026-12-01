(() => {
    const panel = document.getElementById('order-progress');
    if (!panel || panel.dataset.live !== 'true') return;
    const message = document.getElementById('live-status');
    const id = panel.dataset.orderId;
    let attempts = 0;
    function sorted(value) {
        if (Array.isArray(value)) return value.map(sorted);
        if (value !== null && typeof value === 'object') return Object.fromEntries(Object.keys(value).sort().map(key => [key, sorted(value[key])]));
        return value;
    }
    async function check() {
        if (document.hidden) { window.setTimeout(check, 5000); return; }
        try {
            const response = await fetch('/api/v1/orders/' + encodeURIComponent(id), { credentials: 'same-origin', headers: { Accept: 'application/json' }, cache: 'no-store' });
            if (!response.ok) throw new Error('Status unavailable');
            const order = await response.json();
            const bytes = new TextEncoder().encode(JSON.stringify(sorted({ status: order.status, progress: order.progress })));
            const digest = await window.crypto.subtle.digest('SHA-256', bytes);
            const current = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
            if (panel.dataset.version !== current) { window.location.reload(); return; }
            if (++attempts < 60) { window.setTimeout(check, 5000); return; }
        } catch (error) { /* The saved order remains accessible by refreshing the page. */ }
        if (message) message.textContent = 'Automatic checks paused. Refresh status to see the latest confirmation.';
    }
    window.setTimeout(check, 1000);
})();
