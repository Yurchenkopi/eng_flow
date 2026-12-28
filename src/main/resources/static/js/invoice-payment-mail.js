(() => {
    const selection = document.querySelectorAll('input[form="invoice-mail-selection"][name="invoiceIds"]');
    const prepare = document.querySelector('#invoice-mail-selection button');
    const count = document.querySelector('#invoice-mail-count');
    const refresh = () => {
        const selected = Array.from(selection).filter(input => input.checked).length;
        if (prepare) prepare.disabled = selected === 0;
        if (count) count.textContent = selected ? 'Выбрано счетов: ' + selected : '';
    };
    selection.forEach(input => input.addEventListener('change', refresh));
    refresh();
    document.querySelectorAll('[data-add-mail]').forEach(button => {
        button.hidden = false;
        button.addEventListener('click', () => {
            const field = document.getElementById('payment-to');
            const address = button.dataset.addMail;
            const entered = field.value.split(/[,;\r\n]+/).map(x => x.trim().toLowerCase());
            if (!entered.includes(address.toLowerCase())) {
                field.value = [field.value.trim(), address].filter(Boolean).join('\n');
            }
            field.focus();
        });
    });
    const body = document.getElementById('payment-body');
    if (body && body.value.split('\n').some(line => line.split('\t').length === 4)) {
        const panel = document.createElement('div');
        panel.className = 'mb-2';
        const switcher = document.createElement('button');
        switcher.type = 'button';
        switcher.className = 'btn btn-secondary btn-sm mb-2';
        const label = document.querySelector('label[for="payment-body"]');
        const read = () => {
            const parts = [];
            for (const section of panel.children) {
                if (section.matches('textarea')) {
                    parts.push(section.value);
                } else {
                    parts.push(Array.from(section.querySelectorAll('tr'), row =>
                        Array.from(row.querySelectorAll('input'), cell => cell.value).join('\t')).join('\n'));
                }
            }
            body.value = parts.join('\n');
        };
        const build = () => {
            panel.replaceChildren();
            const groups = [];
            body.value.split('\n').forEach(line => {
                const table = line.split('\t').length === 4;
                const prev = groups[groups.length - 1];
                if (!prev || prev.table !== table) groups.push({table, lines: [line]});
                else prev.lines.push(line);
            });
            groups.forEach(group => {
                if (!group.table) {
                    const field = document.createElement('textarea');
                    field.className = 'form-control mb-2';
                    field.rows = Math.max(2, Math.min(7, group.lines.length));
                    field.setAttribute('aria-label', 'Текст пояснения');
                    field.value = group.lines.join('\n');
                    panel.appendChild(field);
                    return;
                }
                const wrap = document.createElement('div');
                wrap.className = 'table-responsive mb-2';
                const table = document.createElement('table');
                table.className = 'table table-sm mb-0';
                group.lines.forEach((line, i) => {
                    const row = table.insertRow();
                    line.split('\t').forEach((value, j) => {
                        const cell = document.createElement(i === 0 ? 'th' : 'td');
                        row.appendChild(cell);
                        const input = document.createElement('input');
                        input.className = 'form-control form-control-sm';
                        input.value = value;
                        input.setAttribute('aria-label', (i === 0 ? 'Заголовок ' : 'Строка ' + i + ', ') + group.lines[0].split('\t')[j]);
                        cell.appendChild(input);
                    });
                });
                wrap.appendChild(table);
                panel.appendChild(wrap);
            });
            if (groups.length && groups[groups.length - 1].table) {
                const extra = document.createElement('textarea');
                extra.className = 'form-control mb-2';
                extra.rows = 2;
                extra.placeholder = 'Дополнительный текст (необязательно)';
                extra.setAttribute('aria-label', extra.placeholder);
                panel.appendChild(extra);
            }
            body.hidden = true;
            panel.hidden = false;
            switcher.textContent = 'Править как текст';
            if (label) label.removeAttribute('for');
        };
        switcher.addEventListener('click', () => {
            if (body.hidden) {
                read();
                panel.hidden = true;
                body.hidden = false;
                switcher.textContent = 'Править таблицы';
                if (label) label.htmlFor = body.id;
            } else {
                build();
            }
        });
        panel.addEventListener('input', read);
        body.after(switcher, panel);
        build();
    }
    document.querySelectorAll('[data-mail-submit]').forEach(form => form.addEventListener('submit', () => {
        const button = form.querySelector('button');
        if (button) button.disabled = true;
        const status = form.querySelector('[role=status]');
        if (status) status.hidden = false;
    }));
})();
