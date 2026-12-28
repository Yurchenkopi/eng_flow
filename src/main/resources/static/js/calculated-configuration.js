function bindConfiguration(main, signal, tree) {

    const rows = [...main.querySelectorAll('tr[data-node]')];
    const levels = [...main.querySelectorAll('[data-tree-depth]')];
    const filters = new URLSearchParams(location.search);
    ['contractLineId', 'contractLineIds', 'costItems', 'planning'].forEach(name => filters.delete(name));
    filters.sort();
    const key = 'engflow:configuration:' + main.dataset.selectionKey + ':tree:' + filters.toString();
    const filtered = main.dataset.filtered === 'true';
    const depths = new Map();
    const groups = new Map();
    const parents = [...main.querySelectorAll('[data-parent-select]')];
    const parts = [...main.querySelectorAll('[data-part-select]')];
    const actForm = main.querySelector('#act-selection');
    const actScope = main.querySelector('[data-act-scope]');
    const actAll = main.querySelector('[data-select-acts]');
    const acts = [...main.querySelectorAll('.scope-allocation')];
    const engineering = [...main.querySelectorAll('.procurement-check')];
    const all = main.querySelector('[data-select-visible]');
    const selectedOnly = main.querySelector('[data-selected-only]');
    const batch = main.querySelector('#batch-buy');
    const material = main.querySelector('#material-selection');
    const preferredSupplier = main.querySelector('#procurement-supplier');
    let activeLevel = filtered ? 'all' : '0';
    let expanded;

    rows.forEach(row => {
        depths.set(row.dataset.node, row.dataset.parent ? depths.get(row.dataset.parent) + 1 : 0);
    });
    parts.forEach(box => {
        box.checked = box.dataset.selected === 'true';
        const product = box.dataset.product;
        if (!groups.has(product)) groups.set(product, []);
        groups.get(product).push(box);
    });

    try {
        const savedTree = tree ?? JSON.parse(sessionStorage.getItem(key));
        if (Array.isArray(savedTree?.nodes)) {
            activeLevel = savedTree.level;
            if (tree && levels.some(button => button.dataset.treeDepth === activeLevel)) {
                setLevel(activeLevel);
            } else {
                expanded = new Set(savedTree.nodes);
            }
        }
    } catch {
        // Expansion is optional when storage is disabled.
    }

    function setLevel(level) {
        activeLevel = level;
        expanded = new Set(rows.filter(row => level === 'all' || depths.get(row.dataset.node) < Number(level))
            .map(row => row.dataset.node));
    }

    function toggleLevel(button, pressed) {
        button.setAttribute('aria-pressed', String(pressed));
    }

    function renderTree() {
        const visibility = new Map();
        const selectedProducts = new Set(parts.filter(box => box.checked).map(box => box.dataset.product));
        if (selectedOnly && !selectedProducts.size) selectedOnly.checked = false;

        rows.forEach(row => {
            const {node, parent, product} = row.dataset;
            const visible = parent ? visibility.get(parent) && expanded.has(parent)
                : !selectedOnly?.checked || selectedProducts.has(product);
            visibility.set(node, visible);
            row.classList.toggle('d-none', !visible);
            const button = row.querySelector('[data-expand]');
            if (button) {
                button.textContent = expanded.has(node) ? '▾' : '▸';
                button.setAttribute('aria-expanded', String(expanded.has(node)));
            }
        });
        if (selectedOnly?.checked) {
            acts.filter(box => !selectedProducts.has(box.dataset.product)).forEach(box => box.checked = false);
        }
        levels.forEach(button => toggleLevel(button, button.dataset.treeDepth === activeLevel));
        try {
            sessionStorage.setItem(key, JSON.stringify({level: activeLevel, nodes: [...expanded]}));
        } catch {
            // Expansion still works on this page.
        }
    }

    function eligibleParents() {
        return parents.filter(box => !box.disabled && !box.closest('tr').classList.contains('d-none'));
    }

    const plural = new Intl.PluralRules('ru');
    function selectionLabel(count) {
        const word = {one: 'изделие', few: 'изделия', many: 'изделий'};
        return 'Выбрано: ' + count + ' ' + (word[plural.select(count)] ?? word.many);
    }

    const costHost = main.querySelector('[data-selection-cost]');
    const costForm = main.querySelector('#selection-cost');
    let previewKey = null;
    let previewTimer;
    let previewRequest;
    function cancelPreview() {
        clearTimeout(previewTimer);
        previewRequest?.abort();
    }
    signal.addEventListener('abort', cancelPreview, {once: true});

    function showSelectedCost(selected) {
        if (!costHost || !costForm) return;
        const keys = selected.map(box => box.dataset.key);
        const key = keys.join(',');
        if (key === previewKey) return;
        cancelPreview();
        const serverRendered = previewKey === null && costHost.querySelector('[data-cost-summary-result]');
        previewKey = key;
        costHost.hidden = !keys.length;
        if (!keys.length) {
            costHost.replaceChildren();
            return;
        }
        // A detailed calculation includes the compact value for the same selected keys.
        if (serverRendered) return;
        costHost.textContent = 'По счетам: …';
        const controller = new AbortController();
        previewRequest = controller;
        previewTimer = setTimeout(async () => {
            try {
                const body = new URLSearchParams(new FormData(costForm));
                body.set('costItems', key);
                const token = document.querySelector('meta[name=csrf-token]').content;
                const header = document.querySelector('meta[name=csrf-header]').content;
                const response = await fetch(costHost.dataset.url, {
                    method: 'POST', body, headers: {[header]: token}, signal: controller.signal
                });
                if (!response.ok || response.redirected) throw new Error('Cost summary unavailable');
                const result = new DOMParser().parseFromString(await response.text(), 'text/html')
                    .querySelector('[data-cost-summary-result]');
                if (!result) throw new Error('Cost summary missing');
                if (!controller.signal.aborted && previewKey === key) costHost.replaceChildren(result);
            } catch {
                if (!controller.signal.aborted && previewKey === key) {
                    costHost.textContent = 'Сумму не удалось обновить. Откройте расчёт стоимости.';
                }
            }
        }, 160);
    }

    function renderActions() {
        parents.forEach(box => {
            const children = groups.get(box.dataset.product) || [];
            const count = children.filter(child => child.checked).length;
            box.disabled = children.length === 0;
            box.checked = count > 0 && count === children.length;
            box.indeterminate = count > 0 && count < children.length;
            box.closest('tr').classList.toggle('configuration-selected', count > 0);
        });
        parts.forEach(box => box.closest('tr').classList.toggle('configuration-selected', box.checked));
        const active = eligibleParents();
        if (all) {
            all.disabled = active.length === 0;
            all.checked = active.length > 0 && active.every(box => box.checked);
            all.indeterminate = !all.checked && active.some(box => box.checked || box.indeterminate);
        }
        const selected = parts.filter(box => box.checked);
        showSelectedCost(selected);
        if (parents.length) {
            main.querySelector('[data-product-actions]').hidden = selected.length === 0;
            const products = new Set(selected.map(box => box.dataset.product)).size;
            main.querySelector('[data-selection-count]').textContent = selectionLabel(products);
            if (batch) batch.querySelector('[data-batch-action]').disabled = !selected.some(box => box.dataset.buyable === 'true');
            if (material) material.querySelector('button').disabled = !selected.some(box => box.dataset.document === 'true');
        }
        const selectedActs = acts.filter(box => box.checked);
        if (actAll) actAll.disabled = !acts.some(box => box.dataset.available === 'true'
            && (!selectedOnly?.checked || groups.get(box.dataset.product)?.some(part => part.checked)));
        const actActions = main.querySelector('[data-act-actions]');
        if (actActions) {
            actActions.hidden = selectedActs.length === 0;
            main.querySelector('[data-act-count]').textContent = selectionLabel(new Set(selectedActs.map(box => box.dataset.product)).size);
            const selectedLine = actScope.value;
            const scope = new Map(selectedActs.map(box => [box.dataset.line, box.dataset.label]));
            actScope.replaceChildren(...Array.from(scope, ([line, label]) => new Option(label, line)));
            if (scope.has(selectedLine)) actScope.value = selectedLine;
            actScope.hidden = scope.size <= 1;
        }
        acts.forEach(box => box.closest('tr').classList.toggle('configuration-selected', box.checked));
        const engineeringActions = main.querySelector('[data-engineering-actions]');
        if (engineeringActions) {
            const selectedItems = engineering.filter(box => box.checked);
            engineeringActions.hidden = selectedItems.length === 0;
            engineeringActions.querySelector('[data-engineering-count]').textContent = selectionLabel(selectedItems.length);
            const buy = engineeringActions.querySelector('#create-procurement');
            if (buy) buy.disabled = !preferredSupplier.value
                || !selectedItems.some(box => box.dataset.procurementAvailable === 'true');
            engineering.forEach(box => box.closest('tr').classList.toggle('configuration-selected', box.checked));
        }
    }

    function update() {
        renderTree();
        renderActions();
    }

    function chooseProduct(box, checked) {
        for (const child of groups.get(box.dataset.product) || []) child.checked = checked;
    }

    parents.forEach(box => box.addEventListener('change', () => {
        chooseProduct(box, box.checked);
        update();
    }));
    all?.addEventListener('change', () => {
        eligibleParents().forEach(box => chooseProduct(box, all.checked));
        update();
    });
    [...parts, ...acts, ...engineering, selectedOnly, preferredSupplier].filter(Boolean)
        .forEach(box => box.addEventListener('change', update));
    main.querySelector('[data-clear-selection]')?.addEventListener('click', () => {
        parts.forEach(box => box.checked = false);
        update();
    });
    actAll?.addEventListener('click', () => {
        setLevel('all');
        renderTree();
        acts.forEach(box => {
            if (!box.closest('tr').classList.contains('d-none')) box.checked = box.dataset.available === 'true';
        });
        renderActions();
    });
    main.querySelector('[data-clear-acts]')?.addEventListener('click', () => {
        acts.forEach(box => box.checked = false);
        update();
    });
    main.querySelector('[data-clear-engineering]')?.addEventListener('click', () => {
        engineering.forEach(box => box.checked = false);
        update();
        updateTableActions();
    });

    levels.forEach(button => button.addEventListener('click', () => {
        setLevel(button.dataset.treeDepth);
        update();
    }));
    main.querySelectorAll('[data-expand]').forEach(button => button.addEventListener('click', () => {
        const id = button.dataset.expand;
        activeLevel = '';
        if (expanded.has(id)) expanded.delete(id); else expanded.add(id);
        update();
    }));

    function fields(form, name, values, event) {
        form.querySelectorAll('[data-generated]').forEach(input => input.remove());
        if (!values.length) {
            event.preventDefault();
            return;
        }
        values.forEach(value => {
            const input = document.createElement('input');
            input.type = 'hidden';
            input.name = name;
            input.value = value;
            input.dataset.generated = '';
            form.append(input);
        });
    }

    main.querySelector('#rfq-selection')?.addEventListener('submit', event => {
        const keys = parts.length ? parts.filter(box => box.checked).map(box => box.value)
            : engineering.filter(box => box.checked).map(box => box.dataset.rfqKey || '0:' + box.value);
        fields(event.target, 'key', keys, event);
    });
    batch?.addEventListener('submit', event => {
        fields(batch, 'selection', parts.filter(box => box.checked && box.dataset.buyable === 'true').map(box => box.value), event);
        batch.elements.returnUrl.value = location.pathname + location.search;
    });
    material?.addEventListener('submit', event => {
        fields(material, 'itemIds', [...new Set(parts.filter(box => box.checked && box.dataset.document === 'true').map(box => box.dataset.item))], event);
    });
    // A calculation belongs to the exact selection displayed when it was made.
    const invalidateCost = () => {
        main.querySelector('#cost-result')?.remove();
        main.querySelector('#cost-notice')?.remove();
        const url = new URL(location.href);
        if (url.searchParams.has('costItems')) {
            url.searchParams.delete('costItems');
            history.replaceState(history.state, '', url);
        }
    };
    [...parents, ...parts, ...engineering, all].filter(Boolean).forEach(box => {
        box.addEventListener('change', invalidateCost);
    });
    main.querySelectorAll('[data-clear-selection],[data-clear-engineering]').forEach(button => {
        button.addEventListener('click', invalidateCost);
    });
    main.querySelector('[data-copy-cost]')?.addEventListener('click', async event => {
        const button = event.currentTarget;
        const table = main.querySelector('.configuration-cost-table');
        if (!table) return;
        const rows = [...table.rows].map(row => [...row.cells].map(cell => {
            const summary = cell.querySelector('summary');
            return (summary || cell).innerText.replace(/\s*\n\s*/g, ' ').trim();
        }).join('\t')).join('\n');
        try {
            await navigator.clipboard.writeText(rows);
            button.textContent = 'Скопировано';
        } catch {
            button.textContent = 'Не удалось скопировать';
        }
    });
    main.querySelector('#selection-cost')?.addEventListener('submit', event => {
        const keys = parts.filter(box => box.checked).map(box => box.dataset.key);
        fields(event.target, 'costItems', keys.length ? [keys.join(',')] : [], event);
    });
    main.querySelector('#procurement-selection')?.addEventListener('submit', event => {
        fields(event.target, 'itemIds', engineering.filter(box => box.checked && box.dataset.procurementAvailable === 'true')
            .map(box => box.value), event);
    });
    actForm?.addEventListener('submit', event => {
        const selected = acts.filter(box => box.checked && box.dataset.line === actScope.value);
        if (selected.length) {
            actForm.elements.projectId.value = selected[0].dataset.project;
            actForm.elements.contractLineId.value = actScope.value;
        }
        fields(actForm, 'allocationIds', [...new Set(selected.map(box => box.value))], event);
    });
    main.querySelectorAll('.configuration-parent[data-href]').forEach(row => {
        const url = new URL(row.dataset.href, location.origin);
        url.searchParams.set('configurationReturn', location.pathname + location.search);
        row.dataset.href = url.pathname + url.search;
        const editor = row.querySelector('a[href$="/edit"]');
        if (editor) editor.href = row.dataset.href;
    });

    const scroller = main.querySelector('.workspace-panel > .table-responsive');
    if (scroller) {
        const resize = new ResizeObserver(() => {
            scroller.classList.toggle('has-overflow', scroller.scrollWidth > scroller.clientWidth + 1);
        });
        resize.observe(scroller);
        resize.observe(scroller.querySelector('table'));
        signal.addEventListener('abort', () => resize.disconnect(), {once: true});
    }
    if (!expanded) setLevel(activeLevel);
    update();
    return () => ({level: activeLevel, nodes: [...expanded]});
}

(() => {
    let main = document.querySelector('.configuration-workspace');
    if (main && location.pathname.endsWith('/configuration/cost')) {
        const toolbar = main.querySelector('[data-configuration-filters]');
        const url = new URL(toolbar.action, location.href);
        url.search = new URLSearchParams(new FormData(toolbar)).toString();
        history.replaceState(history.state, '', url);
    }
    if (!main) return;

    let listeners = new AbortController();
    let treeState = bindConfiguration(main, listeners.signal);
    let request;
    let timer;
    let current = 0;
    let pending = false;
    let pendingScope;
    const filterForm = '[data-configuration-filters], [data-context-picker], .configuration-tiles form';

    const applied = new WeakMap();
    function snapshot(menu) {
        return [...menu.querySelectorAll('[name]')].map(field => ({
            name: field.name, value: field.value, checked: field.type !== 'checkbox' || field.checked
        }));
    }

    function restore(menu, values) {
        menu.querySelectorAll('[name]').forEach((field, index) => {
            const saved = values[index];
            if (saved?.name !== field.name) return;
            if (field.type === 'checkbox') field.checked = values.some(v => v.value === field.value && v.checked);
            else field.value = saved.value;
        });
        syncBranches(menu);
    }

    function commit(menu) {
        const values = snapshot(menu);
        applied.set(menu, values);
        const active = values.some(({name, value, checked}) => {
            if (name === 'sort') return value !== menu.querySelector('[name=sort]').options[0].value;
            if (name === 'direction') return value === 'desc';
            return checked && value.trim() !== '';
        });
        menu.querySelector('summary').classList.toggle('context-active', active);
    }

    function initializeFilters() {
        main.querySelectorAll('[data-composite]').forEach(commit);
        syncBranches(main);
    }

    function parameters(form, submitter) {
        const data = new FormData(form, submitter ?? undefined);
        if (form.matches('[data-context-picker]')) {
            data.set('contractLineIds', [...form.querySelectorAll('[data-context-line]:checked')]
                .map(box => box.value).join(','));
        }
        // All requests share the same committed filters, even during a pending refresh.
        const toolbar = main.querySelector('[data-configuration-filters]');
        const filters = new FormData(toolbar);
        toolbar.querySelectorAll('[data-composite]').forEach(menu => {
            const values = applied.get(menu);
            values.forEach(field => filters.delete(field.name));
            values.filter(field => field.checked).forEach(field => filters.append(field.name, field.value));
        });
        const local = name => !['contractLineIds', 'planning', 'quick'].includes(name);
        for (const name of new Set(data.keys())) {
            if (local(name)) data.delete(name);
        }
        for (const [name, value] of filters) {
            if (local(name)) data.append(name, value);
        }
        if (form.matches('[data-context-picker]')) pendingScope = data.get('contractLineIds');
        if (pendingScope) data.set('contractLineIds', pendingScope);
        // Re-evaluate the exact calculated selection under the new filters; never turn
        // a filtered-out explicit selection into an implicit whole-contract result.
        new URLSearchParams(location.search).getAll('costItems').forEach(value => data.append('costItems', value));
        const url = new URL(form.action, location.href);
        url.search = new URLSearchParams(data).toString();
        return url;
    }

    function schedule(form, delay, submitter) {
        const url = parameters(form, submitter);
        const serial = ++current;
        clearTimeout(timer);
        request?.abort();
        pending = true;
        main.setAttribute('aria-busy', 'true');
        timer = setTimeout(() => refresh(url, serial), delay);
    }

    async function refresh(url, serial) {
        request = new AbortController();
        try {
            const response = await fetch(url, {signal: request.signal});
            if (serial !== current) return;
            if (!response.ok || response.redirected) throw new Error('Configuration load failed');
            const html = await response.text();
            if (serial !== current) return;
            const next = new DOMParser().parseFromString(html, 'text/html').querySelector('.configuration-workspace');
            if (!next) throw new Error('Configuration is missing');
            const menus = [...main.querySelectorAll('.context-picker')];
            const active = menus.findIndex(menu => menu.open);
            const draft = menus[active]?.matches('[data-composite]') ? snapshot(menus[active]) : null;
            const focus = document.activeElement;
            const focusedForm = focus.closest('form');
            const focusIndex = focusedForm && [...focusedForm.elements].indexOf(focus);
            const focusName = focus.name;
            const focusValue = focus.value;
            const textRange = focus instanceof HTMLInputElement && focus.selectionStart != null
                ? [focus.selectionStart, focus.selectionEnd] : null;
            const sameScope = next.dataset.selectionKey === main.dataset.selectionKey;
            const preferred = main.querySelector('#batch-buy [name=supplierId],#procurement-supplier')?.value;
            const tree = sameScope && treeState();
            const scrollLeft = main.querySelector('.workspace-panel > .table-responsive')?.scrollLeft ?? 0;
            const scrollTop = window.scrollY;
            // Carry only the latest selection still visible in the new context. A cost
            // result in flight must not resurrect items the user just deselected.
            const selectedKeys = new Set([...main.querySelectorAll('[data-part-select]:checked')]
                .map(box => box.dataset.key));
            const incomingParts = [...next.querySelectorAll('[data-part-select]')];
            const changed = incomingParts.some(box =>
                (box.dataset.selected === 'true') !== selectedKeys.has(box.dataset.key));
            incomingParts.forEach(box => { box.dataset.selected = String(selectedKeys.has(box.dataset.key)); });
            if (changed) {
                next.querySelector('#cost-result')?.remove();
                next.querySelector('#cost-notice')?.remove();
                next.querySelector('[data-selection-cost]')?.replaceChildren();
                url.searchParams.delete('costItems');
            }
            if (sameScope) {
                const ids = new Set([...main.querySelectorAll('.procurement-check:checked')].map(box => box.value));
                next.querySelectorAll('.procurement-check').forEach(box => { box.checked = ids.has(box.value); });
            }
            listeners.abort();
            main.replaceWith(next);
            main = next;
            history.replaceState(history.state, '', url);
            listeners = new AbortController();
            bindTableActions(main);
            initializeFilters();
            const supplier = main.querySelector('#batch-buy [name=supplierId],#procurement-supplier');
            if (supplier && preferred && [...supplier.options].some(option => option.value === preferred)) {
                supplier.value = preferred;
            }
            treeState = bindConfiguration(main, listeners.signal, tree && tree.level !== '0' ? tree : null);
            const menu = active < 0 ? null : main.querySelectorAll('.context-picker')[active];
            if (menu && (!draft || sameScope)) {
                if (draft) restore(menu, draft);
                menu.open = true;
            }
            const nextForm = menu?.querySelector('form') || main.querySelector('[data-configuration-filters]');
            if (focusedForm?.matches(filterForm) && focusIndex >= 0) {
                const controls = [...nextForm.elements];
                const control = controls.find(el => el.name === focusName && el.type === focus.type
                    && (el.type !== 'checkbox' || el.value === focusValue));
                const target = control ?? menu?.querySelector('summary');
                target?.focus({preventScroll: true});
                if (control && textRange) control.setSelectionRange(...textRange);
            }
            const table = main.querySelector('.workspace-panel > .table-responsive');
            if (table) table.scrollLeft = scrollLeft;
            window.scrollTo(0, scrollTop);
        } catch (error) {
            if (serial === current && error.name !== 'AbortError') {
                window.location.assign(url);
            }
        } finally {
            if (serial === current) {
                pending = false;
                pendingScope = undefined;
                main.removeAttribute('aria-busy');
            }
        }
    }

    document.addEventListener('submit', event => {
        if (!main.contains(event.target)) return;
        if (event.target.matches(filterForm)) {
            event.preventDefault();
            schedule(event.target, 0, event.submitter);
        } else if (pending) {
            event.preventDefault();
            event.stopImmediatePropagation();
        }
    }, true);

    document.addEventListener('input', event => {
        const input = event.target;
        const form = input.closest('[data-configuration-filters]');
        if (input.closest('[data-composite]')) return;
        if (form && input.matches('input[type=text],input:not([type]),input[type=search]') && !event.isComposing) {
            schedule(form, 300);
        }
    });

    document.addEventListener('change', event => {
        const input = event.target;
        const form = input.closest('[data-context-picker],[data-configuration-filters]');
        if (!form) return;
        if (input.matches('[data-context-line]')) {
            if (!form.querySelector('[data-context-line]:checked')) {
                input.checked = true;
                return;
            }
        } else if (input.matches('[data-tree-parent]')) {
            input.closest('[data-tree-branch]').querySelectorAll('[data-tree-leaf]').forEach(box => box.checked = input.checked);
        } else if (!input.matches('select,[data-tree-leaf]')) {
            return;
        }
        syncBranches(form);
        if (!input.closest('[data-composite]')) schedule(form, 120);
    });

    document.addEventListener('click', event => {
        const apply = event.target.closest('[data-apply-filter]');
        if (apply) {
            const menu = apply.closest('[data-composite]');
            commit(menu);
            menu.open = false;
            menu.querySelector('summary').focus();
            schedule(apply.form, 0);
            return;
        }
        const all = event.target.closest('[data-context-all]');
        if (all && main.contains(all)) {
            syncBranches(all.closest('details'));
            schedule(all.form, 120);
        }
    });

    function syncBranches(root) {
        root.querySelectorAll('[data-context-picker]').forEach(form => {
            const choices = [...form.querySelectorAll('[data-context-line]')];
            const selectedCount = choices.filter(box => box.checked).length;
            choices.forEach(box => box.disabled = box.checked && selectedCount === 1);
        });
        root.querySelectorAll('[data-tree-branch]').forEach(branch => {
            const parent = branch.querySelector('[data-tree-parent]');
            const leaves = [...branch.querySelectorAll('[data-tree-leaf]')];
            parent.disabled = leaves.length === 0;
            parent.checked = leaves.length > 0 && leaves.every(box => box.checked);
            parent.indeterminate = !parent.checked && leaves.some(box => box.checked);
        });
    }

    document.addEventListener('keydown', event => {
        if (event.key === 'Enter' && event.target.matches('[data-composite] input')) event.preventDefault();
    });
    document.addEventListener('toggle', event => {
        const menu = event.target;
        if (!main.contains(menu)) return;
        if (menu.matches('[data-composite]:not([open])')) restore(menu, applied.get(menu));
        if (menu.open) syncBranches(menu);
    }, true);
    initializeFilters();
})();
