(() => {
    'use strict';
    const form = document.getElementById('procurement-lines-editor');
    if (!form || form.dataset.editable !== 'true') return;
    const one = (selector, root = form) => root.querySelector(selector);
    const all = (selector, root = form) => [...root.querySelectorAll(selector)];
    const body = one('[data-lines]'), template = one('#procurement-line-template').content;
    const rows = () => all('[data-procurement-line][data-editable="true"]', body);
    const options = all('option[value]', template).filter(o => o.value);
    const field = (row, name) => one('[name="' + name + '"]', row);
    const save = one('[data-save]'), status = one('[data-save-state]'), problem = one('[data-problem]');
    const serialize = row => ({
        id: row.dataset.id || null, projectItemId: row.dataset.projectItemId || field(row, 'projectItemId')?.value || null,
        quantity: field(row, 'quantity').value || null, notes: field(row, 'notes').value, deleted: row.classList.contains('is-removed')
    });
    const originals = new Map(rows().map(row => [row, JSON.stringify(serialize(row))]));
    const changed = () => rows().filter(row => originals.get(row) !== JSON.stringify(serialize(row)));
    let dirty = false, saving = false, leaving = false;
    const refresh = () => {
        const selected = new Set(rows().map(row => field(row, 'projectItemId')?.value).filter(Boolean));
        const blanks = rows().filter(row => field(row, 'projectItemId')?.value === '');
        for (const select of all('select', body)) {
            for (const o of select.options) o.disabled = !!o.value && selected.has(o.value) && o.value !== select.value;
        }
        const available = options.filter(o => !selected.has(o.value));
        one('[data-add]').disabled = saving || !available.length || !!blanks.length;
        one('[data-add-all]').disabled = saving || !available.length;
        one('[data-no-candidates]').hidden = !!available.length;
        one('[data-empty]').hidden = !!one('[data-procurement-line]',body);
        dirty = !!changed().length;
        status.textContent = saving ? 'Сохранение…' : dirty ? 'Есть несохранённые изменения' : '';
        status.classList.toggle('is-dirty', dirty);
        save.disabled = saving || !dirty;
        return {available, blanks};
    };
    const append = () => {
        const row = one('tr', template).cloneNode(true);
        row.classList.add('is-new');
        body.append(row);
        return row;
    };
    const choose = row => {
        const opt = field(row, 'projectItemId').selectedOptions[0], q = field(row, 'quantity');
        const {step, remaining, unit, suppliers} = opt?.dataset || {};
        q.disabled = !step;
        q.value = remaining || ''; q.max = remaining || ''; q.step = step || 'any'; q.min = step || '';
        one('td[data-unit]',row).textContent = unit || '';
        one('td[data-suppliers]',row).textContent = suppliers || '';
    };
    one('[data-add]').addEventListener('click', () => {
        const row = append();
        refresh(); field(row, 'projectItemId').focus();
    });
    one('[data-add-all]').addEventListener('click', () => {
        const {available, blanks} = refresh();
        available.forEach((o, i) => {
            const row = blanks[i] || append(); field(row, 'projectItemId').value = o.value; choose(row);
        });
        refresh();
    });
    const show = message => {problem.textContent = message; problem.hidden = !message;};
    const clear = row => {
        for (const label of all('[data-error]',row)) {label.hidden = true; label.textContent = '';}
        for (const input of all('[aria-invalid]',row)) {
            input.removeAttribute('aria-invalid'); input.removeAttribute('aria-describedby'); input.classList.remove('is-invalid');
        }
    };
    let serial = 0;
    const mark = (row, name, message) => {
        if (!row) return;
        const label = all('[data-error]',row).find(el => el.dataset.error === name) || one('[data-error="row"]',row);
        if (!label) return;
        label.id ||= 'procurement-issue-' + (++serial);
        label.hidden = false; label.textContent = message;
        const input = row.querySelector('[name="'+name+'"]');
        if (input) {
            input.setAttribute('aria-invalid','true'); input.setAttribute('aria-describedby',label.id); input.classList.add('is-invalid');
        }
    };
    const validationMessage = (row, input) => {
        if (input.name !== 'quantity') return input.validationMessage;
        const unit = one('td[data-unit]', row).textContent.trim();
        const amount = value => [value.replace('.', ','), unit].filter(Boolean).join(' ');
        const v = input.validity;
        if (v.badInput || v.valueMissing) return 'Введите количество.';
        if (v.rangeOverflow) return 'Допустимо не более ' + amount(input.max);
        if (v.rangeUnderflow) {
            const reason = input.dataset.documentFloor === 'true' ? ' (с учётом счетов и приходов)' : '';
            return 'Минимальное количество: ' + amount(input.min) + reason;
        }
        if (v.stepMismatch) return input.step === '1' ? 'Введите целое количество (шаг 1).'
                : 'Допустимый шаг количества: ' + amount(input.step);
        return input.validationMessage;
    };
    body.addEventListener('click', e => {
        const button = e.target.closest('[data-remove]'); if (!button || saving) return;
        const row = button.closest('[data-procurement-line]');
        const restore = row.classList.contains('is-removed');
        if (row.dataset.id && !restore && !confirm('Удалить позицию при сохранении изменений?')) return;
        if (!row.dataset.id) row.remove();
        else {
            row.classList.toggle('is-removed',!restore);
            all('input',row).forEach(i => i.disabled = !restore);
            button.textContent = restore ? 'Удалить' : 'Вернуть';
        }
        clear(row); show(''); refresh();
    });
    for (const type of ['change','input']) body.addEventListener(type, e => {
        const row = e.target.closest('[data-procurement-line]'); if (!row || saving) return;
        if (type === 'change' && e.target.name === 'projectItemId') choose(row);
        clear(row); show('');
        if (type === 'change' && e.target.name === 'quantity' && !e.target.validity.valid) {
            mark(row, 'quantity', validationMessage(row, e.target));
        }
        refresh();
    });
    window.addEventListener('beforeunload', e => {
        if (dirty && !leaving) {e.preventDefault(); e.returnValue = '';}
    });
    const guard = e => {
        if (!dirty || e.defaultPrevented) return;
        if (saving || !confirm('Покинуть страницу без сохранения изменений позиций закупки?')) {
            e.preventDefault(); return;
        }
        leaving = true; window.setTimeout(() => {leaving = false;}, 1500);
    };
    document.addEventListener('click', e => {
        const link = e.target.closest('a[href]');
        if (link && !e.ctrlKey && !e.metaKey && !e.shiftKey && link.target !== '_blank' && !link.hasAttribute('download')
                && !link.getAttribute('href').startsWith('#')) guard(e);
    });
    document.addEventListener('submit', e => {if (e.target !== form) guard(e);});
    form.addEventListener('submit', async e => {
        e.preventDefault();
        if (saving || !dirty) return;
        const batch = changed(); show('');
        for (const row of batch) {
            clear(row);
            for (const input of all('input,select',row)) {
                if (!input.disabled && !input.validity.valid) {
                    mark(row,input.name,validationMessage(row, input)); input.focus(); return;
                }
            }
        }
        const request = {revision:form.dataset.revision,rows:batch.map(serialize)};
        const controls = all('input:not(:disabled), select:not(:disabled), button:not(:disabled)');
        saving = true; controls.forEach(el => el.disabled = true); refresh();
        try {
            const headers = {'Content-Type':'application/json','Accept':'application/json'};
            const header = document.querySelector('meta[name="csrf-header"]')?.content;
            const token = document.querySelector('meta[name="csrf-token"]')?.content;
            if (header && token) headers[header] = token;
            const response = await fetch(form.action,{method:'POST',credentials:'same-origin',headers,body:JSON.stringify(request)});
            const data = (response.headers.get('content-type') || '').includes('json') ? await response.json() : {};
            if (response.ok && data.saved) {leaving = true; dirty = false; location.reload(); return;}
            show(data.message || (response.redirected || response.status === 403 ? 'Нет доступа или сеанс завершён.' : 'Изменения не сохранены.'));
            for (const err of data.errors || []) mark(batch[err.index],err.field,err.message);
        } catch {
            show('Подтверждение не получено. Проверьте сохранённые позиции перед повтором.');
        } finally {
            if (!leaving) {
                saving = false; controls.forEach(el => el.disabled = false); refresh();
                one('[aria-invalid="true"]')?.focus(); problem.scrollIntoView({block:'nearest'});
            }
        }
    });
    refresh();
})();
