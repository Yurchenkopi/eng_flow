(() => {
    'use strict';
    const form = document.getElementById('invoice-lines-editor');
    if (!form || form.dataset.editable !== 'true') return;
    const one = (selector, root = form) => root.querySelector(selector);
    const all = (selector, root = form) => Array.from(root.querySelectorAll(selector));
    const body = one('[data-lines]');
    const template = document.getElementById('invoice-line-template');
    const rows = () => all('[data-invoice-line]', body);
    const control = (row, name) => row.querySelector('[name="' + name + '"]');
    const names = ['quantity', 'unitPrice', 'notes', 'deliveryTermType', 'deliveryTermDays', 'plannedDeliveryDate'];
    const status = one('[data-save-state]'), problem = one('[data-problem]'), save = one('[data-save]');
    let saving = false, navigates = false, dirty = false;
    let errorNumber = 0;
    const serialize = row => {
        const get = name => control(row, name)?.value ?? '';
        const type = get('deliveryTermType');
        return {
            id: row.dataset.id || null, procurementLineId: row.dataset.procurementLineId || get('procurementLineId') || null,
            quantity: get('quantity'), unitPrice: get('unitPrice') || null, notes: get('notes'),
            deliveryTermType: type || null,
            deliveryTermDays: ['WORKING_DAYS', 'CALENDAR_DAYS'].includes(type) ? get('deliveryTermDays') : null,
            plannedDeliveryDate: type === 'FIXED_DATE' ? get('plannedDeliveryDate') : null, deleted: row.classList.contains('is-removed')
        };
    };
    const counted = type => ['WORKING_DAYS', 'CALENDAR_DAYS'].includes(type);
    const updateTerm = row => {
        const type = control(row, 'deliveryTermType').value;
        const days = control(row, 'deliveryTermDays'), date = control(row, 'plannedDeliveryDate');
        days.hidden = !counted(type); days.required = counted(type);
        date.hidden = type !== 'FIXED_DATE'; date.required = type === 'FIXED_DATE';
    };
    const original = JSON.stringify(rows().map(serialize));
    // Java stores quantity at scale 4 and price at scale 2, then formats the (unrounded) product at scale 2.
    const scaled = (value, places) => {
        const text = String(value ?? '').replace(',', '.');
        if (!/^(?:\d+(?:\.\d*)?|\.\d+)$/.test(text)) return null;
        const [units, fraction = ''] = text.split('.');
        if (fraction.length > places || units.length > 40) return null;
        return BigInt((units || '0') + fraction.padEnd(places, '0'));
    };
    const amount = obj => {
        const q = scaled(obj.quantity, 4), p = scaled(obj.unitPrice, 2);
        return (q === null || p === null || q === 0n) ? null : q * p;
    };
    const currencyCode = form.dataset.currency;
    const currencyLabel = new Intl.NumberFormat('ru-RU', {style:'currency', currency:currencyCode})
        .formatToParts(0).find(part => part.type === 'currency')?.value || currencyCode;
    const symbol = ({RUB:'₽', USD:'$', EUR:'€', CNY:'¥'})[currencyCode] || currencyLabel;
    const group = new Intl.NumberFormat('ru-RU', {maximumFractionDigits:0});
    const money = micros => {
        const base = micros / 10000n, rest = micros % 10000n;
        const cents = base + (rest > 5000n || (rest === 5000n && base % 2n === 1n) ? 1n : 0n);
        return group.format(cents / 100n) + ',' + String(cents % 100n).padStart(2, '0') + ' ' + symbol;
    };
    const initial = rows().map(serialize);
    const otherAmount = (scaled(form.dataset.knownTotal, 6) ?? 0n) - initial.reduce((sum, obj) => sum + (amount(obj) ?? 0n), 0n);
    const otherMissing = Number(form.dataset.missing) - initial.filter(obj => obj.unitPrice === null).length;
    const options = all('select[name="procurementLineId"] option[value]', template.content).filter(o => o.value);
    const recalculate = () => {
        let total = otherAmount, missing = otherMissing;
        const active = rows(), selected = new Set(), blanks = [];
        for (const row of active) {
            const item = serialize(row), sum = amount(item);
            const lineTotal = one('[data-line-total]', row);
            lineTotal.textContent = item.deleted || sum === null ? '—' : money(sum);
            lineTotal.title = !item.deleted && item.unitPrice === null ? 'Цена не указана' : '';
            if (item.deleted) continue;
            if (item.procurementLineId) {
                selected.add(String(item.procurementLineId));
                if (item.unitPrice === null) missing++;
                if (sum !== null) total += sum;
            } else blanks.push(row);
        }
        for (const row of active) {
            const select = control(row, 'procurementLineId');
            if (select) Array.from(select.options).forEach(o => o.disabled = !!o.value && o.value !== select.value && selected.has(o.value));
        }
        const available = options.filter(o => !selected.has(o.value));
        one('[data-add]').disabled = saving || !available.length || !!blanks.length;
        one('[data-add-all]').disabled = saving || !available.length;
        one('[data-no-candidates]').hidden = !!available.length;
        one('[data-empty]').hidden = !!active.length;
        one('[data-total-label]').textContent = missing ? 'Итого по известным ценам:' : 'Итого:';
        one('[data-total]').textContent = money(total);
        one('[data-missing-label]').hidden = !missing;
        one('[data-missing-label]').textContent = 'Без цены: ' + missing + ' поз.';
        dirty = JSON.stringify(active.map(serialize)) !== original;
        save.disabled = saving || !dirty;
        status.textContent = saving ? 'Сохранение…' : dirty ? 'Есть несохранённые изменения' : '';
        status.classList.toggle('is-dirty',dirty);
        return {available, blanks};
    };
    const choose = row => {
        const option = control(row, 'procurementLineId').selectedOptions[0];
        const quantity = control(row,'quantity');
        const step = option?.dataset.step, remaining = option?.dataset.remaining || '';
        quantity.disabled = !step;
        if (step) { quantity.min = step; quantity.step = step; }
        quantity.max = remaining; quantity.value = remaining;
        control(row,'unitPrice').value = '';
        one('[data-unit-label]',row).textContent = option?.dataset.unit || '';
    };
    const append = () => {
        const row = template.content.querySelector('tr').cloneNode(true);
        row.classList.add('is-new');
        body.append(row);
        updateTerm(row);
        return row;
    };
    one('[data-add]').addEventListener('click', () => {
        if (saving) return;
        const row = append();
        recalculate();
        control(row,'procurementLineId').focus();
    });
    one('[data-add-all]').addEventListener('click', () => {
        if (saving) return;
        const {available, blanks} = recalculate();
        available.forEach((option, i) => {
            const row = blanks[i] || append();
            control(row,'procurementLineId').value = option.value;
            choose(row);
        });
        recalculate();
    });
    const clearErrors = row => {
        all('[data-error]',row).forEach(el => {el.textContent = ''; el.hidden = true});
        all('[aria-invalid]',row).forEach(input => {
            input.removeAttribute('aria-invalid'); input.removeAttribute('aria-describedby'); input.classList.remove('is-invalid');
        });
    };
    const display = text => {problem.textContent = text; problem.hidden = !text};
    const mark = (row, name, message) => {
        if (!row) return;
        const note = all('[data-error]',row).find(el => el.dataset.error === name) || one('[data-error="row"]',row);
        if (!note) return;
        note.id ||= 'invoice-line-error-' + (++errorNumber);
        note.hidden = false; note.textContent = message;
        const input = names.includes(name) || name === 'procurementLineId' ? control(row,name) : null;
        if (input) {
            input.setAttribute('aria-invalid','true'); input.setAttribute('aria-describedby',note.id); input.classList.add('is-invalid');
        }
    };
    body.addEventListener('click',event => {
        const button = event.target.closest('[data-remove]');
        if (!button || saving) return;
        const row = button.closest('[data-invoice-line]');
        const restore = row.classList.contains('is-removed');
        if (!restore && !window.confirm('Удалить эту позицию? Изменения вступят в силу после общего сохранения.')) return;
        if (!row.dataset.id) { row.remove(); } else {
            row.classList.toggle('is-removed',!restore);
            all('input,select',row).forEach(el => el.disabled = !restore);
            button.textContent = restore ? 'Удалить' : 'Вернуть';
        }
        clearErrors(row); display(''); recalculate();
    });
    const changed = event => {
        const input = event.target;
        const row = input.closest('[data-invoice-line]');
        if (!row || saving) return;
        if (event.type === 'change' && input.name === 'procurementLineId') choose(row);
        if (input.name === 'deliveryTermType' || input.name === 'deliveryTermDays' || input.name === 'plannedDeliveryDate') {
            updateTerm(row); const hint=one('[data-delivery-hint]',row); if(hint) hint.hidden=true;
        }
        clearErrors(row); display(''); recalculate();
    };
    body.addEventListener('change',changed);
    body.addEventListener('input',changed);
    window.addEventListener('beforeunload',event=>{
        if (!dirty || navigates) return;
        event.preventDefault(); event.returnValue='';
    });
    // Do not allow other forms on this card to POST and navigate away without warning.
    document.addEventListener('submit', event => {
        if (event.target === form || !dirty || event.defaultPrevented) return;
        if (!window.confirm('Покинуть страницу без сохранения изменений позиций счёта?')) {
            event.preventDefault(); return;
        }
        navigates = true; window.setTimeout(()=>{navigates=false},1500);
    });
    form.addEventListener('submit', async event => {
        event.preventDefault();
        if (!dirty || saving) return;
        const items=rows();
        display(''); items.forEach(clearErrors);
        let invalid = null;
        for (const row of items) {
            for (const el of all('input,select',row)) {
                if (el.hidden || el.disabled || el.validity.valid) continue;
                mark(row,el.name,el.validationMessage);
                invalid ||= el;
            }
        }
        if (invalid) {display('Проверьте поля, отмеченные в таблице. Ничего не сохранено.'); invalid.focus(); return}
        const request = {revision:form.dataset.revision,rows:items.map(serialize)};
        const locked = all('input:not(:disabled),select:not(:disabled),button:not(:disabled)',form);
        saving=true; locked.forEach(el=>el.disabled=true); recalculate();
        try {
            const headers = {'Content-Type':'application/json','Accept':'application/json'};
            const header = document.querySelector('meta[name=csrf-header]')?.content;
            const token = document.querySelector('meta[name=csrf-token]')?.content;
            if(header && token) headers[header]=token;
            const result=await fetch(form.action,{method:'POST',credentials:'same-origin',headers,body:JSON.stringify(request)});
            const data = (result.headers.get('content-type')||'').includes('json') ? await result.json() : {};
            if (result.ok && data.saved === true) {
                navigates=true; dirty=false; window.location.reload(); return;
            }
            display(data.message || (result.status===403 || result.redirected ? 'Нет доступа или сеанс завершён. Изменения не сохранены.' :
                'Не удалось сохранить позиции. Проверьте соединение и актуальность данных.'));
            for (const err of data.errors || []) mark(items[err.index],err.field,err.message);
        } catch {
            display('Не получено подтверждение сохранения. Проверьте состояние счёта перед повтором.');
        } finally {
            if (!navigates) {
                locked.forEach(el=>el.disabled=false); saving=false; recalculate();
                one('[aria-invalid="true"]')?.focus(); problem.scrollIntoView({block:'nearest'});
            }
        }
    });
    rows().forEach(updateTerm); recalculate();
})();
