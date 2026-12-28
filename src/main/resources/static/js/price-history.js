(() => {
    'use strict';
    const root = document.getElementById('price-history');
    const tools = root?.querySelector('[data-price-tools]');
    if (!tools) return;
    const plot = root.querySelector('[data-price-plot]');
    const svg = plot.querySelector('svg');
    const area = plot.querySelector('.price-plot-area');
    const tip = root.querySelector('[data-price-tip]');
    const note = root.querySelector('[data-price-note]');
    const period = tools.querySelector('[data-price-period]');
    const supplier = tools.querySelector('[data-price-supplier]');
    const money = new Intl.NumberFormat('ru-RU', {minimumFractionDigits: 2, maximumFractionDigits: 12});
    const dateFormat = new Intl.DateTimeFormat('ru-RU', {timeZone: 'UTC'});
    const day = 86400000;
    const entries = Array.from(root.querySelectorAll('tr[data-price-date]'), row => {
        const d = row.dataset;
        return {row, date: Date.parse(d.priceDate + 'T00:00:00Z'), supplier: d.priceSupplierName, id: d.priceSupplierId,
            invoice: d.priceInvoice, native: d.priceNative, currency: d.priceCurrency,
            rub: d.priceRub === undefined || d.priceRub === '' ? null : Number(d.priceRub)};
    });
    if (!entries.length) return;

    const suppliers = new Map(entries.map(e => [e.id, e.supplier]));
    if (suppliers.size > 1) {
        const names = new Map();
        for (const name of suppliers.values()) names.set(name, (names.get(name) || 0) + 1);
        for (const [id, name] of [...suppliers].sort((a, b) => a[1].localeCompare(b[1], 'ru'))) {
            supplier.add(new Option(names.get(name) > 1 ? name + ' · № ' + id : name, id));
        }
        tools.querySelector('[data-price-supplier-label]').hidden = false;
    }
    const s = (tag, attrs, value) => {
        const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
        for (const [k, v] of Object.entries(attrs)) el.setAttribute(k, v);
        if (value !== undefined) el.textContent = value;
        return el;
    };
    function dateBounds(months) {
        if (months === 'all') return [-Infinity, Infinity];
        const today = new Date();
        const y = today.getFullYear(), m = today.getMonth(), d = today.getDate();
        const startMonth = m - Number(months);
        const last = new Date(Date.UTC(y, startMonth + 1, 0)).getUTCDate();
        return [Date.UTC(y, startMonth, Math.min(d, last)), Date.UTC(y, m, d)];
    }

    let visiblePoints = [], lastWidth = 0, pending = 0;
    function later() {
        cancelAnimationFrame(pending);
        pending = requestAnimationFrame(draw);
    }
    function filter() {
        const [from, to] = dateBounds(period.value);
        const visible = entries.filter(e => {
            const match = (!supplier.value || e.id === supplier.value) && e.date >= from && e.date <= to;
            e.row.hidden = !match;
            return match;
        });
        // The server sorts by descending invoice date, invoice ID and line ID.
        visiblePoints = visible.filter(e => e.rub !== null && Number.isFinite(e.rub)).reverse();
        plot.hidden = !visiblePoints.length;
        tip.hidden = true;
        note.textContent = !visible.length ? 'За выбранный период и по указанным поставщикам цен нет.'
            : !visiblePoints.length ? 'В таблице есть цены, но для рублёвого графика не указан курс.'
            : visible.length !== visiblePoints.length ? 'Цены без курса оставлены в таблице и не включены в график.' : '';
        note.hidden = !note.textContent;
        later();
    }

    function draw() {
        const points = visiblePoints;
        if (plot.hidden || !plot.open || !points.length) return;
        const w = Math.round(area.clientWidth), h = 172;
        if (!w) return;
        lastWidth = w;
        tip.hidden = true;
        svg.setAttribute('viewBox', '0 0 ' + w + ' ' + h);
        svg.querySelector('g[data-plot-drawing]')?.remove();
        const group = s('g', {'data-plot-drawing': ''});
        const add = (tag, attrs, value) => group.appendChild(s(tag, attrs, value));
        const first = points[0].date, last = points[points.length - 1].date;
        let low = points[0].rub, high = low;
        for (const p of points) { low = Math.min(low, p.rub); high = Math.max(high, p.rub); }
        const pad = (high - low) * .1 || Math.abs(high) * .05 || 1;
        const min = Math.max(0, low - pad), max = high + pad;
        const minLabel = Math.max(0, Math.min(12, Math.ceil(-Math.log10(max - min)) + 1));
        const scaleFormat = new Intl.NumberFormat('ru-RU', {maximumFractionDigits: minLabel});
        const values = [max, (max + min) / 2, min];
        let labels = values.map(v => scaleFormat.format(v));
        if (Math.max(...labels.map(v => v.length)) > 12) {
            labels = values.map(v => v.toExponential(3).replace('.', ','));
        }
        const l = Math.max(40, Math.max(...labels.map(v => v.length)) * 7.5 + 8);
        const r = Math.max(l + 10, w - 12), t = 25, b = h - 24;
        const x = date => first === last ? (l + r) / 2 : l + (date - first) / (last - first) * (r - l);
        const y = v => b - (v - min) / (max - min) * (b - t);
        add('text', {x: 2, y: 13, class: 'price-plot-label'}, '₽' + (svg.dataset.priceUnit ? ' / ' + svg.dataset.priceUnit : ''));
        values.forEach((v, i) => {
            add('line', {x1: l, y1: y(v), x2: r, y2: y(v), class: 'price-plot-grid'});
            add('text', {x: l - 6, y: y(v) + 4, 'text-anchor': 'end', class: 'price-plot-label'}, labels[i]);
        });
        const mid = first + Math.round((last - first) / day / 2) * day;
        const ticks = first === last ? [first] : w >= 460 && mid !== first && mid !== last ? [first, mid, last] : [first, last];
        ticks.forEach(d => add('text', {x: x(d), y: h - 4,
            'text-anchor': first === last ? 'middle' : d === first ? 'start' : d === last ? 'end' : 'middle',
            class: 'price-plot-label'}, dateFormat.format(d)));
        if (points.length > 1) add('polyline', {class: 'price-plot-line', 'aria-hidden': 'true',
            points: points.map(p => x(p.date) + ',' + y(p.rub)).join(' ')});

        const markers = [], overlaps = new Map();
        const key = p => p.date + '/' + p.rub;
        points.forEach((p, i) => {
            const k = key(p);
            if (!overlaps.has(k)) overlaps.set(k, []);
            overlaps.get(k).push(i);
        });
        function caption(p) {
            const value = money.format(p.rub) + ' ₽' + (p.currency === 'RUB' ? '' : ' (' + money.format(p.native) + ' ' + p.currency + ')');
            return [value, dateFormat.format(p.date) + ' · ' + p.supplier, 'Счёт № ' + p.invoice];
        }
        function show(i) {
            const p = points[i];
            const lines = caption(p), duplicates = overlaps.get(key(p));
            if (duplicates.length > 1) lines.push('Совпадают: ' + (duplicates.indexOf(i) + 1) + ' из ' + duplicates.length + ' · нажмите для смены');
            tip.replaceChildren(...lines.map((text, n) => {
                const el = document.createElement(n ? 'span' : 'strong');
                el.textContent = text;
                return el;
            }));
            tip.hidden = false;
            const tx = x(p.date) + 10, ty = y(p.rub) - tip.offsetHeight - 8;
            tip.style.left = Math.max(0, Math.min(tx, w - tip.offsetWidth)) + 'px';
            tip.style.top = Math.max(0, Math.min(ty < 0 ? y(p.rub) + 8 : ty, h - tip.offsetHeight)) + 'px';
        }
        let active = 0, shown = -1;
        function setActive(i, focus) {
            markers[active]?.setAttribute('tabindex', '-1');
            active = i;
            markers[i].setAttribute('tabindex', '0');
            if (focus) markers[i].focus({preventScroll: true});
            show(i);
            shown = i;
        }
        function hide() { tip.hidden = true; shown = -1; }
        points.forEach((p, i) => {
            const marker = add('g', {class: 'price-plot-dot', role: 'button', tabindex: i ? '-1' : '0',
                transform: 'translate(' + x(p.date) + ',' + y(p.rub) + ')',
                'aria-label': caption(p).join('; '), 'aria-keyshortcuts': 'ArrowLeft ArrowRight Home End'});
            markers.push(marker);
            marker.append(s('circle', {r: 8}), s('circle', {r: 4}));
            marker.addEventListener('pointerenter', () => { show(i); shown = i; });
            marker.addEventListener('pointerleave', () => { if (!markers.includes(document.activeElement)) hide(); });
            marker.addEventListener('focus', () => setActive(i, false));
            marker.addEventListener('blur', hide);
            marker.addEventListener('pointerdown', ev => ev.preventDefault());
            marker.addEventListener('click', () => {
                const indices = overlaps.get(key(p));
                const next = indices[(indices.indexOf(shown) + 1) % indices.length];
                setActive(next, true);
            });
            marker.addEventListener('keydown', ev => {
                const where = {ArrowLeft: Math.max(0, i - 1), ArrowRight: Math.min(points.length - 1, i + 1), Home: 0, End: points.length - 1};
                if (Object.hasOwn(where, ev.key)) { ev.preventDefault(); setActive(where[ev.key], true); }
                else if (ev.key === 'Enter' || ev.key === ' ') { ev.preventDefault(); marker.dispatchEvent(new Event('click')); }
                else if (ev.key === 'Escape') hide();
            });
        });
        svg.appendChild(group);
    }

    tools.hidden = false;
    supplier.addEventListener('change', filter);
    period.addEventListener('change', filter);
    plot.addEventListener('toggle', later);
    if (window.ResizeObserver) new ResizeObserver(() => {
        if (area.clientWidth !== lastWidth && plot.open && !plot.hidden) later();
    }).observe(area);
    else window.addEventListener('resize', later);
    filter();
})();
