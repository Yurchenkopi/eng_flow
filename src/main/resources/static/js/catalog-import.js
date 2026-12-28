(() => {
    const preview = document.getElementById('import-preview');
    if (!preview) return;
    const allRows = [...preview.querySelectorAll('[data-import-row]')];
    const form = document.getElementById('import-confirm');
    const submit = form.querySelector('button[type=submit]');
    const pageSelect = document.getElementById('import-select-page');
    const count = document.getElementById('import-selected-count');
    const search = document.getElementById('import-search');
    const error = document.getElementById('import-error');
    const refreshLink = document.getElementById('import-refresh');
    const sourceTemplate = document.getElementById('import-supplier-template');
    const previous = document.getElementById('import-prev'), next = document.getElementById('import-next');
    const pageStatus = document.getElementById('import-page-status');
    const orgs = new Map([...document.querySelectorAll('#import-organizations option')].map(o => [
        o.value, {id: Number(o.value.split(' · ')[0]), supplier: o.dataset.supplier === 'true'}
    ]));
    const one = (parent, selector) => parent.querySelector(selector);
    const checked = row => one(row, '.import-row-check').checked;
    const rowsOnPage = () => filtered.slice(page * pageSize, (page + 1) * pageSize);
    const pageSize = 80;
    let filter = 'ALL', filtered = allRows, page = 0, pending = false;
    const normalize = s => (s || '').trim().toLocaleLowerCase('ru-RU');

    function complain(message, row) {
        error.textContent = message;
        error.hidden = false;
        if (row) {
            filter = 'ALL'; search.value = ''; refreshFilter();
            page = Math.floor(filtered.indexOf(row) / pageSize);
            renderPage();
            row.classList.add('import-row-invalid');
            row.scrollIntoView({block: 'center', behavior: 'instant'});
        } else error.scrollIntoView({block: 'nearest'});
    }

    function updateItem(row) {
        const existing = one(row, '.import-item-action').value === 'USE_EXISTING';
        const match = one(row, '.import-item-match');
        if (match) match.hidden = !existing;
        one(row, '.import-designation').readOnly = existing;
        one(row, '.import-name').readOnly = existing;
        const unit = one(row, '.import-unit');
        unit.querySelector('[data-historical]')?.remove();
        const chosen = match?.selectedOptions[0]?.dataset;
        if (existing && chosen?.unit) {
            if (![...unit.options].some(option => option.value === chosen.unit)) {
                const historical = new Option(chosen.unitName, chosen.unit);
                historical.dataset.historical = 'true';
                unit.add(historical);
            }
            unit.value = chosen.unit;
        }
        unit.disabled = existing;
        one(row, '.import-unit-help').textContent = existing ? 'Из справочника' : '';
    }

    function updateSupplier(supplier) {
        const action = one(supplier, '.import-supplier-action').value;
        const name = one(supplier, '.import-supplier-name');
        const org = one(supplier, '.import-supplier-org');
        name.hidden = action === 'USE_EXISTING' || action === 'SKIP';
        org.hidden = action !== 'USE_EXISTING';
        const alias = one(supplier, '.import-alias');
        // Only a named source actually mapped to a selected organization can be remembered.
        const hasSource = !!supplier.dataset.source && !supplier.hasAttribute('data-split');
        alias.disabled = (action !== 'USE_EXISTING' && action !== 'CREATE') || !hasSource;
        if (alias.disabled) alias.checked = false;
        one(supplier, '.import-alias-toggle').hidden = !hasSource || action === 'SKIP';
    }

    function updateReview(row) {
        const required = row.dataset.review === 'true' || [...row.querySelectorAll('.import-supplier')].some(supplier => {
            if (one(supplier, '.import-supplier-action').value !== 'USE_EXISTING') return false;
            const org = orgs.get(one(supplier, '.import-supplier-org').value);
            return org && !org.supplier;
        });
        row.dataset.requiresReview = String(required);
        one(row, '.import-confirm-label').hidden = !required;
    }

    function updateCount() {
        const selected = allRows.filter(checked).length;
        const visible = rowsOnPage();
        const selectedVisible = visible.filter(checked).length;
        count.textContent = 'Выбрано: ' + selected + ' из ' + allRows.length;
        pageSelect.checked = visible.length > 0 && selectedVisible === visible.length;
        pageSelect.indeterminate = selectedVisible > 0 && selectedVisible < visible.length;
        pageSelect.disabled = visible.length === 0;
        submit.disabled = pending || selected === 0;
    }

    function renderPage() {
        const visible = new Set(rowsOnPage());
        allRows.forEach(row => row.hidden = !visible.has(row));
        pageStatus.textContent = filtered.length ? (page * pageSize + 1) + '–' + Math.min(filtered.length, (page + 1) * pageSize)
            + ' из ' + filtered.length : 'Нет подходящих строк';
        previous.disabled = page === 0;
        next.disabled = (page + 1) * pageSize >= filtered.length;
        updateCount();
    }

    function matchesFilter(row) {
        const query = normalize(search.value);
        return (filter === 'ALL' || row.dataset.status === filter) && (!query
            || normalize(one(row, '.import-designation').value + ' ' + one(row, '.import-name').value).includes(query));
    }

    function refreshFilter() {
        filtered = allRows.filter(matchesFilter);
        page = 0;
        preview.querySelectorAll('[data-import-filter]').forEach(button => {
            button.setAttribute('aria-pressed', String(button.dataset.importFilter === filter));
        });
        renderPage();
    }

    preview.querySelectorAll('[data-import-filter]').forEach(button => {
        button.addEventListener('click', () => { filter = button.dataset.importFilter; refreshFilter(); });
    });
    preview.querySelectorAll('[data-filter-count]').forEach(span => {
        const status = span.dataset.filterCount;
        span.textContent = String(status === 'ALL' ? allRows.length : allRows.filter(r => r.dataset.status === status).length);
    });
    search.addEventListener('input', refreshFilter);
    previous.addEventListener('click', () => { if (page > 0) { page--; renderPage(); } });
    next.addEventListener('click', () => { if ((page + 1) * pageSize < filtered.length) { page++; renderPage(); } });
    pageSelect.addEventListener('change', () => {
        rowsOnPage().forEach(row => one(row, '.import-row-check').checked = pageSelect.checked);
        updateCount();
    });
    document.getElementById('import-select-all').addEventListener('click', () => {
        filtered.forEach(row => one(row, '.import-row-check').checked = true); updateCount();
    });
    document.getElementById('import-clear-all').addEventListener('click', () => {
        allRows.forEach(row => one(row, '.import-row-check').checked = false); updateCount();
    });
    document.getElementById('import-assign-unit').addEventListener('click', () => {
        const chosen = document.getElementById('import-bulk-unit').value;
        if (!chosen) return;
        allRows.filter(checked).forEach(row => {
            if (one(row, '.import-item-action').value === 'CREATE') one(row, '.import-unit').value = chosen;
        });
    });

    function addSupplier(row, source, split) {
        const extra = sourceTemplate.content.firstElementChild.cloneNode(true);
        extra.dataset.source = source || '';
        if (split) extra.setAttribute('data-split', '');
        one(extra, '.import-supplier-source').textContent = source || 'Добавлен вручную';
        one(row, '.import-suppliers').append(extra);
        updateSupplier(extra);
        updateReview(row);
        one(extra, '.import-supplier-name').focus();
    }

    preview.addEventListener('change', event => {
        const row = event.target.closest('[data-import-row]');
        if (!row) return;
        row.classList.remove('import-row-invalid');
        if (event.target.matches('.import-item-action,.import-item-match')) updateItem(row);
        if (event.target.matches('.import-supplier-action')) updateSupplier(event.target.closest('.import-supplier'));
        updateReview(row);
        updateCount();
    });
    preview.addEventListener('click', event => {
        const button = event.target.closest('button');
        const row = event.target.closest('[data-import-row]');
        if (!row || !button) return;
        const supplier = button.closest('.import-supplier');
        if (button.hasAttribute('data-add-supplier')) addSupplier(row, '', false);
        if (button.hasAttribute('data-remove-supplier')) { supplier.remove(); updateReview(row); }
        if (button.hasAttribute('data-split-supplier')) {
            supplier.setAttribute('data-split', '');
            updateSupplier(supplier);
            addSupplier(row, supplier.dataset.source, true);
        }
        if (button.hasAttribute('data-use-org')) {
            one(supplier, '.import-supplier-action').value = 'USE_EXISTING';
            one(supplier, '.import-supplier-org').value = button.dataset.label;
            updateSupplier(supplier);
            updateReview(row);
        }
        if (button.hasAttribute('data-bulk-supplier')) {
            const source = normalize(supplier.dataset.source);
            if (!source || supplier.hasAttribute('data-split')) return;
            const action = one(supplier, '.import-supplier-action').value;
            if (!action) return;
            const name = one(supplier, '.import-supplier-name').value;
            const org = one(supplier, '.import-supplier-org').value;
            const alias = one(supplier, '.import-alias').checked;
            if (!window.confirm('Применить это сопоставление во всех строках с таким же исходным названием поставщика?')) return;
            preview.querySelectorAll('.import-supplier').forEach(other => {
                if (normalize(other.dataset.source) !== source || other.hasAttribute('data-split')) return;
                one(other, '.import-supplier-action').value = action;
                one(other, '.import-supplier-name').value = name;
                one(other, '.import-supplier-org').value = org;
                one(other, '.import-alias').checked = alias;
                updateSupplier(other);
                updateReview(other.closest('[data-import-row]'));
            });
        }
    });

    function decisions() {
        const result = [];
        for (const row of allRows) {
            const selected = checked(row), action = one(row, '.import-item-action').value;
            const designation = one(row, '.import-designation').value.trim(), name = one(row, '.import-name').value.trim();
            const itemId = Number(one(row, '.import-item-match')?.value) || null;
            const unitId = Number(one(row, '.import-unit').value) || null;
            const confirmed = one(row, '.import-reviewed').checked;
            const suppliers = [];
            if (selected) {
                if (row.dataset.requiresReview === 'true' && !confirmed) return complain('Подтвердите выбор в позиции ' + (designation || name), row);
                if (action === 'USE_EXISTING' && !itemId) return complain('Выберите существующее изделие: ' + (designation || name), row);
                if (action === 'CREATE' && (!name || !unitId)) return complain('Укажите наименование и единицу измерения: ' + designation, row);
                for (const supplier of row.querySelectorAll('.import-supplier')) {
                    const sourceName = supplier.dataset.source;
                    const supplierAction = one(supplier, '.import-supplier-action').value;
                    const supplierName = one(supplier, '.import-supplier-name').value.trim();
                    const organizationId = orgs.get(one(supplier, '.import-supplier-org').value)?.id || null;
                    const rememberAlias = one(supplier, '.import-alias').checked;
                    if (!supplierAction) return complain('Разрешите сопоставление поставщика: ' + sourceName, row);
                    if (supplierAction === 'CREATE' && !supplierName) return complain('Укажите название нового поставщика', row);
                    if (supplierAction === 'USE_EXISTING' && !organizationId) return complain('Выберите организацию из подсказок', row);
                    suppliers.push({sourceName, name: supplierName, action: supplierAction, organizationId, rememberAlias});
                }
            }
            result.push({key: row.dataset.key, selected, action, itemId, designation, name, unitId, suppliers, confirmed});
        }
        return result;
    }

    form.addEventListener('submit', async event => {
        event.preventDefault();
        if (pending) return;
        error.hidden = true; refreshLink.hidden = true;
        const values = decisions();
        if (!values || !values.some(row => row.selected)) return;
        if (!window.confirm('Подтвердить импорт выбранных изделий и поставщиков в справочники?')) return;
        pending = true; updateCount();
        try {
            const headers = {'Content-Type': 'application/json'};
            const csrfHeader = document.querySelector('meta[name=csrf-header]')?.content;
            const csrfToken = document.querySelector('meta[name=csrf-token]')?.content;
            if (csrfHeader && csrfToken) headers[csrfHeader] = csrfToken;
            const response = await fetch(form.action, {method: 'POST', headers,
                body: JSON.stringify({token: form.elements.token.value, confirmed: true, decisions: values})});
            const data = (response.headers.get('content-type') || '').includes('json') ? await response.json() : {};
            if (response.ok && data.url) { window.location.assign(data.url); return; }
            complain(data.message || (response.status === 403 ? 'Доступ к импорту закрыт.' : 'Импорт не выполнен. Проверьте сеанс и данные.'));
            if (data.refreshUrl) {
                refreshLink.href = data.refreshUrl;
                refreshLink.hidden = false;
            }
        } catch {
            complain('Нет подтверждения результата. Проверьте журнал импорта перед повтором.');
        } finally {
            pending = false; updateCount();
        }
    });

    allRows.forEach(row => {
        updateItem(row);
        row.querySelectorAll('.import-supplier').forEach(updateSupplier);
        updateReview(row);
    });
    refreshFilter();
})();
