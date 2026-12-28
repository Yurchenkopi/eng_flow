document.querySelectorAll('[data-procurement-options]').forEach(editor => {
    const form = editor.closest('form');
    const fixed = editor.dataset.fixedContext === 'true';
    const supplier = form.querySelector('[name="supplier.id"]');
    const contract = form.querySelector('[name="contractLineId"]');
    const choice = editor.querySelector('[data-draft-choice]');
    const all = editor.querySelector('[data-draft-all]');
    const add = editor.querySelector('[data-draft-add]');
    const status = editor.querySelector('[data-draft-status]');
    const body = editor.querySelector('[data-draft-rows]');
    let options = [], requestVersion = 0;
    const draft = new Map([...body.querySelectorAll('[data-id]')].map(row =>
        [row.dataset.id, {id: row.dataset.id, quantity: row.dataset.quantity}]));
    const cells = (tr, text) => {
        const td = document.createElement('td');
        if (text !== undefined) td.textContent = text;
        tr.append(td);
        return td;
    };
    const displayQuantity = value => String(value).replace('.', ',');
    function render() {
        const available = options.filter(option => !draft.has(String(option.id)));
        choice.replaceChildren(new Option('Выберите позицию', ''));
        available.forEach(option => choice.add(new Option(option.label + ' · остаток ' + displayQuantity(option.remaining) + ' ' + option.unit, option.id)));
        add.disabled = available.length === 0;
        all.disabled = available.length === 0 || (!fixed && contract?.value === '0');
        all.textContent = 'Добавить все позиции (' + available.length + ')';
        status.textContent = !fixed && (!supplier?.value || !contract?.value) ? 'Укажите договор и поставщика'
            : available.length + ' доступно';
        body.replaceChildren();
        for (const [id, entry] of draft) {
            const option = options.find(o => String(o.id) === id);
            const row = document.createElement('tr');
            const label = cells(row, option?.label || entry.label || ('Позиция #' + id));
            if (!option) {
                label.classList.add('text-danger');
                label.append(' · контекст или остаток изменился');
            }
            const input = document.createElement('input');
            input.type = 'number';
            input.name = 'lineQuantities';
            input.className = 'form-control form-control-sm';
            input.value = entry.quantity;
            input.required = true;
            input.disabled = !option;
            input.min = option?.step ?? '';
            input.step = option?.step ?? 'any';
            if (option) input.max = option.remaining;
            input.addEventListener('input', () => entry.quantity = input.value);
            const hidden = document.createElement('input');
            hidden.type = 'hidden';
            hidden.name = 'lineItemIds';
            hidden.value = id;
            cells(row).append(input, hidden);
            cells(row, option?.unit || '—');
            cells(row, option ? displayQuantity(option.remaining) : '—');
            const remove = document.createElement('button');
            remove.type = 'button';
            remove.className = 'btn btn-outline-danger btn-sm';
            remove.textContent = 'Убрать';
            remove.addEventListener('click', () => { draft.delete(id); render(); });
            cells(row).append(remove);
            body.append(row);
        }
        const save = form.querySelector('[data-save-draft]');
        if (save) save.disabled = draft.size === 0;
    }
    function append(option) {
        const id = String(option.id);
        if (!draft.has(id)) draft.set(id, {id, label: option.label, quantity: String(option.remaining)});
    }
    all.addEventListener('click', () => {
        options.forEach(append);
        render();
    });
    add.addEventListener('click', () => {
        const option = options.find(o => String(o.id) === choice.value);
        if (option) append(option);
        render();
    });
    async function refresh() {
        const version = ++requestVersion;
        options = [];
        render();
        if (!fixed && (!supplier?.value || !contract?.value)) return;
        try {
            const url = new URL(editor.dataset.procurementOptions, location.origin);
            if (!fixed) {
                url.searchParams.set('supplierId', supplier.value);
                url.searchParams.set('contractLineId', contract.value);
            }
            const response = await fetch(url);
            if (!response.ok) throw new Error('Не удалось получить позиции');
            const result = await response.json();
            if (version !== requestVersion) return;
            options = result;
            render();
        } catch (error) {
            if (version === requestVersion) status.textContent = 'Не удалось получить позиции. Проверьте поставщика и договор.';
        }
    }
    supplier?.addEventListener('change', refresh);
    contract?.addEventListener('change', refresh);
    form.addEventListener('submit', event => {
        if ([...draft.keys()].some(id => !options.some(o => String(o.id) === id))) {
            event.preventDefault();
            status.textContent = 'Удалите или измените несовместимые позиции перед сохранением.';
        }
    });
    refresh();
});
