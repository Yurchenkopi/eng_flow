(() => {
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
    const columns = line => {
        const n = line.split('\t').length;
        return n >= 3 && n <= 5 ? n : 0;
    };
    if (body && body.value.split('\n').some(columns)) {
        const panel = document.createElement('div');
        panel.className = 'mb-2';
        const switcher = document.createElement('button');
        switcher.type = 'button';
        switcher.className = 'btn btn-secondary btn-sm mb-2';
        const label = document.querySelector('label[for="payment-body"]');
        const sections = new Map();
        const noteLine = line => /^\t[^\t]*$/.test(line);
        const read = () => {
            const parts = [];
            for (const section of panel.children) {
                if (section.matches('textarea')) {
                    if (!section.dataset.optionalTail || section.value) parts.push(section.value);
                } else {
                    parts.push(sections.get(section).map(cells => cells.join('\t')).join('\n'));
                }
            }
            body.value = parts.join('\n');
        };
        const build = () => {
            panel.replaceChildren();
            sections.clear();
            const groups = [];
            body.value.split('\n').forEach(line => {
                const prev = groups[groups.length - 1];
                const table = prev && prev.table === 3 && noteLine(line) ? 3 : columns(line);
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
                const rows = group.lines.map(line => line.split('\t'));
                sections.set(wrap, rows);
                const field = (cell, i, j, name) => {
                    const input = document.createElement('input');
                    input.className = 'form-control form-control-sm';
                    input.value = rows[i][j];
                    input.setAttribute('aria-label', name);
                    input.addEventListener('input', () => { rows[i][j] = input.value; });
                    cell.appendChild(input);
                };
                for (let i = 0; i < rows.length; i++) {
                    const row = table.insertRow();
                    const names = rows[0];
                    const cell = (tr, column, index) => {
                        const td = document.createElement(index === 0 ? 'th' : 'td');
                        tr.appendChild(td);
                        field(td, index, column, (index === 0 ? 'Заголовок ' : 'Строка ' + index + ', ') + names[column]);
                        return td;
                    };
                    if (!i || group.table !== 3 || rows[i].length === 2) {
                        rows[i].forEach((value, j) => cell(row, j, i));
                        continue;
                    }
                    cell(row, 0, i);
                    cell(row, 1, i);
                    const file = cell(row, 2, i);
                    const first = i;
                    while (i + 1 < rows.length && rows[i + 1].length === 3 && rows[i + 1][2] === '') {
                        i++;
                        const next = table.insertRow();
                        cell(next, 0, i);
                        cell(next, 1, i);
                    }
                    file.rowSpan = i - first + 1;
                    if (i + 1 < rows.length && rows[i + 1].length === 2) {
                        field(file, ++i, 1, 'Примечание к распределению');
                    }
                }
                wrap.appendChild(table);
                panel.appendChild(wrap);
            });
            if (groups.length && groups[groups.length - 1].table) {
                const extra = document.createElement('textarea');
                extra.className = 'form-control mb-2';
                extra.rows = 2;
                extra.dataset.optionalTail = 'true';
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
