(() => {
    const main = document.querySelector('[data-selection-key]');
    if (!main) return;
    const key = 'engflow:configuration:' + main.dataset.selectionKey;
    let selected = {};
    let expanded = new Set();
    try {
        selected = JSON.parse(sessionStorage.getItem(key) || '{}');
        expanded = new Set(JSON.parse(sessionStorage.getItem(key + ':expanded') || '[]'));
    } catch (error) {
        selected = {};
    }
    const parts = [...main.querySelectorAll('[data-part-select]')];
    const parents = [...main.querySelectorAll('[data-parent-select]')];
    const partKeys = new Set(parts.map(box => box.dataset.key));
    const groups = new Map();
    parts.forEach(box => {
        if (!groups.has(box.dataset.product)) groups.set(box.dataset.product, []);
        groups.get(box.dataset.product).push(box);
    });
    const nodes = [...main.querySelectorAll('[data-node]')];
    const selectedOnly = main.querySelector('[data-selected-only]');
    const all = main.querySelector('[data-select-visible]');
    const save = () => {
        sessionStorage.setItem(key, JSON.stringify(selected));
        sessionStorage.setItem(key + ':expanded', JSON.stringify([...expanded]));
    };
    function showRows() {
        const visibility = new Map();
        nodes.forEach(row => {
            const parent = row.dataset.parent;
            const visible = parent ? visibility.get(parent) && expanded.has(parent)
                : !selectedOnly.checked || Object.values(selected).some(entry => entry.product === row.dataset.product);
            visibility.set(row.dataset.node, visible);
            row.classList.toggle('d-none', !visible);
            const button = row.querySelector('[data-expand]');
            if (button) {
                button.textContent = expanded.has(row.dataset.node) ? '▾' : '▸';
                button.setAttribute('aria-expanded', expanded.has(row.dataset.node));
            }
        });
    }
    function choose(box, value) {
        if (value) selected[box.dataset.key] = {value: box.value, product: box.dataset.product, item: box.dataset.item};
        else delete selected[box.dataset.key];
    }
    function update() {
        parts.forEach(box => {
            box.checked = Object.hasOwn(selected, box.dataset.key);
            box.closest('tr').classList.toggle('configuration-selected', box.checked);
        });
        parents.forEach(box => {
            const children = groups.get(box.dataset.product) || [];
            const count = children.filter(child => child.checked).length;
            box.disabled = children.length === 0;
            box.checked = count > 0 && count === children.length;
            box.indeterminate = count > 0 && count < children.length;
            box.closest('tr').classList.toggle('configuration-selected', count > 0);
        });
        const count = Object.keys(selected).length;
        const products = new Set(Object.values(selected).map(value => value.product)).size;
        const hidden = Object.keys(selected).filter(value => !partKeys.has(value)).length;
        main.querySelector('[data-selection-count]').textContent = 'Изделий: ' + products + ' · позиций: ' + count +
            (hidden ? ' · вне фильтра: ' + hidden : '');
        const visible = parts.filter(box => !selectedOnly.checked || box.checked);
        if (all) {
            all.disabled = visible.length === 0;
            all.checked = visible.length > 0 && visible.every(box => box.checked);
            all.indeterminate = visible.some(box => box.checked) && !all.checked;
        }
        const button = main.querySelector('[data-batch-action]');
        if (button) button.disabled = count === 0;
        save();
        showRows();
    }
    parts.forEach(box => box.addEventListener('change', () => { choose(box, box.checked); update(); }));
    parents.forEach(box => box.addEventListener('change', () => {
        (groups.get(box.dataset.product) || []).forEach(child => choose(child, box.checked));
        update();
    }));
    all?.addEventListener('change', () => {
        parts.filter(box => !selectedOnly.checked || box.checked).forEach(box => choose(box, all.checked));
        update();
    });
    selectedOnly.checked = sessionStorage.getItem(key + ':only') === 'true';
    selectedOnly.addEventListener('change', () => {
        sessionStorage.setItem(key + ':only', String(selectedOnly.checked));
        update();
    });
    main.querySelector('[data-clear-selection]').addEventListener('click', () => { selected = {}; update(); });
    main.querySelectorAll('[data-expand]').forEach(button => button.addEventListener('click', () => {
        const id = button.dataset.expand;
        if (expanded.has(id)) expanded.delete(id); else expanded.add(id);
        save(); showRows();
    }));
    main.querySelector('[data-expand-all]').addEventListener('click', () => {
        expanded = new Set(nodes.filter(row => !row.dataset.parent).map(row => row.dataset.node));
        save(); showRows();
    });
    main.querySelector('[data-collapse-all]').addEventListener('click', () => { expanded.clear(); save(); showRows(); });
    main.querySelector('#batch-buy')?.addEventListener('submit', event => {
        const form = event.target;
        form.querySelectorAll('[data-generated]').forEach(input => input.remove());
        Object.values(selected).forEach(value => append(form, 'selection', value.value));
        form.elements.returnUrl.value = location.pathname + location.search;
    });
    main.querySelector('#material-selection')?.addEventListener('submit', event => {
        const form = event.target;
        form.querySelectorAll('[data-generated]').forEach(input => input.remove());
        const checked = [...main.querySelectorAll('.material-item:checked')];
        if (!checked.length) new Set(Object.values(selected).map(value => value.item)).forEach(item => append(form, 'itemIds', item));
    });
    function append(form, name, value) {
        const input = document.createElement('input');
        input.type = 'hidden';
        input.name = name;
        input.value = value;
        input.dataset.generated = '';
        form.append(input);
    }
    update();
})();
