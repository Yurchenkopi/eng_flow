(() => {
    const compose = document.querySelector('#rfq-compose');
    const template = compose?.querySelector('[data-template]');
    function applyTemplate() {
        const option = template.selectedOptions[0];
        compose.elements.subject.value = option.dataset.subject;
        compose.elements.body.value = option.dataset.body;
        compose.elements.format.value = option.dataset.format;
    }
    template?.addEventListener('change', applyTemplate);
    if (template) compose.elements.format.value = template.selectedOptions[0].dataset.format;
    const addresses = compose?.querySelector('[data-addresses]');
    const emptyRow = addresses?.firstElementChild.cloneNode(true);
    function refreshHints() {
        const picked = compose.querySelector('[data-email]:checked');
        const manual = [...addresses.rows].find(row => row.querySelector('[name=email]').value.trim());
        const name = (picked?.dataset.contact ?? manual?.querySelector('[name=contactName]').value ?? '').trim();
        const supplier = picked?.dataset.company || compose.dataset.supplier || '';
        const entries = new Map();
        for (const row of compose.querySelectorAll('[data-catalog]')) {
            const input = row.querySelector('[name=quantity]');
            if (!/^\d+(\.\d{1,4})?$/.test(input.value)) continue;
            const [whole, frac = ''] = input.value.split('.');
            const scaled = BigInt(whole) * 10000n + BigInt(frac.padEnd(4, '0'));
            const {catalog, designation, name: item, unit} = row.dataset;
            const entry = entries.get(catalog) || {designation: designation || '', item, unit, amount: 0n};
            entry.amount += scaled;
            entries.set(catalog, entry);
        }
        const rendered = [...entries.values()].map(({designation, item, unit, amount}, index) => {
            const frac = String(amount % 10000n).padStart(4, '0').replace(/0+$/, '');
            return [String(index + 1), designation, item, (amount / 10000n) + (frac ? ',' + frac : '') + ' ' + unit];
        });
        const rows = compose.querySelector('[data-external-rows]');
        rows.replaceChildren(...rendered.map(values => {
            const row = document.createElement('tr');
            values.forEach(value => { row.insertCell().textContent = value; });
            return row;
        }));
        const items = rendered.map(([number, designation, item, quantity]) =>
            number + '. ' + [designation, item].filter(Boolean).join(' ') + ': ' + quantity).join('\n');
        const sources = [...compose.querySelectorAll('[data-catalog]')];
        const selectedContext = key => [...new Set(sources.map(row => row.dataset[key]).filter(Boolean))].join(', ');
        const signature = compose.elements.signatureId.selectedOptions[0]?.dataset.body || '';
        const values = {contactName: name, supplierName: supplier, greeting: name ? 'Добрый день, ' + name + '!' : 'Добрый день!',
            items, signature, projectDesignation: selectedContext('project'), contractNumber: selectedContext('contract')};
        for (const button of compose.querySelectorAll('[data-var]')) {
            const key = button.dataset.var;
            const value = values[key] ?? button.dataset.value;
            const individual = ['contactName', 'supplierName', 'greeting'].includes(key) && countAddresses() > 1;
            button.title = '{{' + key + '}} — ' + button.dataset.description + (value ? (individual ? ' (первое письмо): ' : ': ') + value : '');
        }
    }
    function countAddresses() {
        const to = [...compose.querySelectorAll('[name=email], [data-email]:checked')].map(e => e.dataset.email || e.value);
        to.push(...compose.elements.pasted.value.split(/[,;\r\n]+/));
        return new Set(to.map(v => v.toLowerCase().trim()).filter(Boolean)).size;
    }
    function count() {
        compose.querySelector('[data-count]').textContent = 'Индивидуальных писем: ' + countAddresses();
        refreshHints();
    }
    if (compose) {
        count();
        compose.addEventListener('input', count);
        compose.querySelector('[data-add]').addEventListener('click', () => {
            const row = emptyRow.cloneNode(true);
            addresses.append(row);
            row.querySelector('input').focus();
        });
        addresses.addEventListener('click', e => {
            if (e.target.closest('[data-remove]')) { e.target.closest('tr').remove(); count(); }
        });
        compose.addEventListener('click', e => {
            const remove = e.target.closest('[data-remove-item]');
            if (!remove || compose.querySelectorAll('[data-catalog]').length <= 1) return;
            remove.closest('tr').remove();
            const remaining = compose.querySelectorAll('[data-remove-item]');
            remaining.forEach(button => { button.disabled = remaining.length === 1; });
            refreshHints();
        });
        compose.addEventListener('change', e => {
            if (e.target.matches('[name=additional]')) {
                const q = e.target.closest('tr').querySelector('[name=quantity]');
                q.max = e.target.checked ? e.target.dataset.remaining : e.target.dataset.repeat;
                q.value = Math.min(Number(q.max), Number(e.target.dataset.suggested));
                refreshHints();
            } else {
                count();
            }
        });
    }
    const last = new WeakMap();
    document.addEventListener('focusin', e => {
        if (e.target.matches('[name=subject], [name=body]')) last.set(e.target.form, e.target);
    });
    document.addEventListener('click', async e => {
        if (e.target.closest('[data-back]')) history.back();
        const variable = e.target.closest('[data-var]');
        if (variable) {
            const form = variable.closest('form');
            const box = last.get(form) || form.elements.body;
            box.setRangeText('{{' + variable.dataset.var + '}}', box.selectionStart, box.selectionEnd, 'end');
            box.dispatchEvent(new Event('input', {bubbles: true}));
            box.focus();
        }
        const subjectButton = e.target.closest('[data-copy-subject]');
        if (subjectButton) {
            const card = subjectButton.closest('article');
            const status = card.querySelector('[data-copy-status]');
            try {
                await navigator.clipboard.writeText(card.querySelector('[data-title]').textContent);
                status.textContent = 'Тема скопирована.';
            } catch { status.textContent = 'Выделите тему и нажмите Ctrl+C.'; }
            return;
        }
        const button = e.target.closest('[data-copy]');
        if (!button) return;
        const card = button.closest('article');
        const plain = card.querySelector('[data-plain]').textContent;
        const content = card.querySelector('[data-rich]');
        const rich = content.innerHTML;
        const status = card.querySelector('[data-copy-status]');
        try {
            await navigator.clipboard.write([new ClipboardItem({
                'text/plain': new Blob([plain], {type:'text/plain'}),
                'text/html': new Blob([rich], {type:'text/html'})
            })]);
            status.textContent = 'Письмо скопировано с оформлением.';
            return;
        } catch { /* On HTTP or with denied clipboard permission, use the browser's copy event. */ }
        const selection = window.getSelection();
        const range = document.createRange();
        range.selectNodeContents(content);
        selection.removeAllRanges();
        selection.addRange(range);
        let copied = false;
        const copyRich = event => {
            if (!event.clipboardData) return;
            event.clipboardData.setData('text/plain', plain);
            event.clipboardData.setData('text/html', rich);
            event.preventDefault();
            copied = true;
        };
        document.addEventListener('copy', copyRich);
        try { document.execCommand('copy'); } catch { /* Keep selection for manual copying. */ }
        finally { document.removeEventListener('copy', copyRich); }
        if (copied) selection.removeAllRanges();
        status.textContent = copied ? 'Письмо скопировано с оформлением.' : 'Письмо выделено. Нажмите Ctrl+C, чтобы скопировать с оформлением.';
    });
    const picker = document.querySelector('[data-letter-select]');
    if (picker) {
        const cards = [...document.querySelectorAll('[data-letter-card]')];
        function show(id) {
            const active = cards.find(card => card.id === id) || cards[0];
            picker.value = active.id;
            cards.forEach(card => { card.hidden = card !== active; });
            active.querySelector('[data-letter-content]').open = true;
        }
        picker.closest('[data-switcher]').hidden = false;
        show(location.hash.slice(1));
        picker.addEventListener('change', () => {
            show(picker.value);
            history.replaceState(null, '', '#' + picker.value);
        });
        window.addEventListener('hashchange', () => show(location.hash.slice(1)));
    }
    const actions = document.getElementById('rfq-register');
    if (actions) {
        const selected = () => [...document.querySelectorAll('input[form=rfq-register][name=letters]:checked')];
        const send = document.querySelector('button[form=rfq-register][formaction]');
        if (send) {
            send.addEventListener('click', event => {
                const recipients = selected();
                if (recipients.length === 0 || recipients.some(input => input.dataset.mailEligible !== 'true')) {
                    event.preventDefault();
                    alert('Выберите только подготовленные письма или письма с подтверждённой ошибкой отправки.');
                    return;
                }
                if (!confirm('Отправить выбранные письма (' + recipients.length + ')?')) event.preventDefault();
            });
        }
        actions.addEventListener('submit', event => {
            if (selected().length === 0) {
                event.preventDefault();
                alert('Выберите хотя бы одно письмо.');
            }
        });
    }
})();
