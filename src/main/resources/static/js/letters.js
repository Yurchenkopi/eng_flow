(() => {
    'use strict';
    const compose = document.querySelector('[data-compose]');
    if (compose) {
        const list = compose.querySelector('[data-address-list]');
        const recipientStatus = compose.querySelector('[data-recipient-status]');
        function recipientMessage(message, error = false) {
            recipientStatus.textContent = message;
            recipientStatus.classList.toggle('text-danger', error);
        }
        function addressRows() { return [...list.querySelectorAll('[data-address]')]; }
        function addAddress(email = '', name = '', focus = false) {
            const row = list.firstElementChild.cloneNode(true);
            row.querySelector('[name=email]').value = email;
            row.querySelector('[name=contactName]').value = name;
            list.append(row);
            if (focus) row.querySelector('[name=email]').focus();
        }
        compose.querySelector('[data-add-address]').addEventListener('click', () => {
            if (addressRows().length >= 100) {
                recipientMessage('Можно добавить не более 100 получателей.', true);
            } else {
                addAddress('', '', true);
            }
        });
        function csrfHeaders() {
            const header = document.querySelector('meta[name=csrf-header]');
            const token = document.querySelector('meta[name=csrf-token]');
            return header && token ? {[header.content]: token.content} : {};
        }
        function normalizeEmail(email) { return email.trim().toLowerCase(); }
        function pastedEmails() {
            return compose.elements.pasted.value.split(/[,;\r\n]+/).map(normalizeEmail).filter(Boolean);
        }
        function chosenEmailAddresses() {
            return [...compose.querySelectorAll('[name=contactId]:checked')].map(box => normalizeEmail(box.dataset.email || ''));
        }
        function existingEmails() {
            return new Set([...addressRows().map(row => normalizeEmail(row.querySelector('[name=email]').value)),
                ...pastedEmails(), ...chosenEmailAddresses()].filter(Boolean));
        }
        const excel = compose.querySelector('[data-recipient-excel]');
        const openExcel = compose.querySelector('[data-open-excel]');
        let importing = false;
        openExcel.addEventListener('click', () => excel.click());
        excel.addEventListener('change', async () => {
            const upload = excel.files[0];
            excel.value = '';
            if (!upload || importing) return;
            if (upload.size > 2 * 1024 * 1024) {
                recipientMessage('Excel-файл должен быть не больше 2 МиБ.', true);
                return;
            }
            importing = true;
            openExcel.disabled = true;
            recipientMessage('Читаю получателей из Excel…');
            try {
                const data = new FormData();
                data.append('file', upload);
                const response = await fetch(excel.dataset.url, {method: 'POST', body: data, headers: csrfHeaders(),
                    credentials: 'same-origin', cache: 'no-store'});
                if (response.redirected || !response.headers.get('Content-Type')?.includes('application/json')) {
                    throw Error('Не удалось прочитать Excel. Проверьте подключение и вход в EngFlow.');
                }
                const result = await response.json();
                if (!response.ok) throw Error(result.error || 'Не удалось прочитать Excel.');
                const known = existingEmails();
                const incoming = [];
                let duplicates = result.duplicates;
                for (const address of result.addresses) {
                    const key = normalizeEmail(address.email);
                    if (known.has(key)) duplicates++;
                    else {
                        incoming.push(address);
                        known.add(key);
                    }
                }
                const blanks = addressRows().filter(row => !row.querySelector('[name=email]').value.trim()
                    && !row.querySelector('[name=contactName]').value.trim());
                const occupiedRows = addressRows().length - blanks.length;
                if (occupiedRows + incoming.length + pastedEmails().length + chosenEmailAddresses().length > 100) {
                    throw Error('С добавлением этого файла будет более 100 получателей. Текущий список не изменён.');
                }
                for (const address of incoming) {
                    const row = blanks.shift();
                    if (row) {
                        row.querySelector('[name=email]').value = address.email;
                        row.querySelector('[name=contactName]').value = address.name;
                    } else addAddress(address.email, address.name);
                }
                while (addressRows().length > 100 && blanks.length) blanks.pop().remove();
                recipientMessage('Добавлено: ' + incoming.length + (duplicates ? ' · Повторяющихся пропущено: ' + duplicates : ''));
            } catch (error) {
                recipientMessage(error.message || 'Не удалось прочитать Excel.', true);
            } finally {
                importing = false;
                openExcel.disabled = false;
            }
        });
        list.addEventListener('click', event => {
            const row = event.target.closest('[data-remove-address]')?.closest('[data-address]');
            if (!row) return;
            if (list.children.length > 1) row.remove();
            else row.querySelectorAll('input').forEach(input => input.value = '');
        });
        compose.querySelector('[data-find-contact]')?.addEventListener('input', event => {
            const query = event.target.value.toLocaleLowerCase().trim();
            compose.querySelectorAll('[data-contact-row]').forEach(row =>
                row.classList.toggle('d-none', !row.textContent.toLocaleLowerCase().includes(query)));
        });
        const subject = compose.elements.subject;
        const body = compose.elements.body;
        let target = body;
        [subject, body].forEach(field => field.addEventListener('focus', () => target = field));
        function insert(field, prefix, suffix = '') {
            const start = field.selectionStart ?? field.value.length;
            const end = field.selectionEnd ?? start;
            const selected = suffix ? field.value.slice(start, end) : '';
            field.setRangeText(prefix + selected + suffix, start, end, 'end');
            if (suffix) field.setSelectionRange(start + prefix.length, start + prefix.length + selected.length);
            field.focus();
            field.dispatchEvent(new Event('input'));
        }
        compose.querySelectorAll('[data-var]').forEach(button => button.addEventListener('click', () =>
            insert(target, '{{' + button.dataset.var + '}}')));
        compose.querySelectorAll('[data-mark]').forEach(button => button.addEventListener('click', () =>
            insert(body, button.dataset.mark, button.dataset.mark)));
        const template = compose.querySelector('[data-template]');
        let last = template.value;
        template.addEventListener('change', () => {
            const choice = template.selectedOptions[0];
            if (choice.value && (subject.value || body.value) && !window.confirm('Заменить текущую тему и текст содержимым шаблона?')) {
                template.value = last;
                return;
            }
            if (choice.value) {
                subject.value = choice.dataset.subject;
                body.value = choice.dataset.body;
            }
            last = template.value;
            body.dispatchEvent(new Event('input'));
        });
        const input = compose.elements.uploads, drop = compose.querySelector('[data-drop]');
        const out = compose.querySelector('[data-upload-list]'), status = compose.querySelector('[data-file-status]');
        let files = [], writable = typeof DataTransfer !== 'undefined';
        const bytes = size => size < 1024 ? size + ' Б' : (size / 1024).toLocaleString('ru', {maximumFractionDigits: 1}) + ' КиБ';
        const retained = () => [...compose.querySelectorAll('[name=retained]:checked')];
        const marker = '{{image}}';
        const inline = compose.querySelector('[data-inline-upload]');
        const inlineButton = compose.querySelector('[data-insert-image]');
        const inlineLabel = compose.querySelector('[data-inline-label]');
        const inlineDisplay = compose.querySelector('[data-inline-display]');
        const inlineThumb = compose.querySelector('[data-inline-thumbnail]');
        const inlineFile = compose.querySelector('[data-inline-file]');
        const inlineHelp = compose.querySelector('[data-inline-help]');
        const previousInline = compose.querySelector('[name=retainInline]');
        const previousThumb = compose.querySelector('[data-previous-thumb]');
        let imageUrl = '', selectedImage = null;
        inline.hidden = true;
        inlineLabel.hidden = true;
        inlineButton.hidden = false;
        inlineButton.addEventListener('click', () => inline.click());
        function ensureMarker() {
            if (!body.value.includes(marker)) {
                const cursor = body.selectionStart ?? body.value.length;
                body.setRangeText(marker, cursor, cursor, 'end');
            }
        }
        function removeMarker() {
            body.value = body.value.split(marker).join('');
        }
        function imageSize() {
            return inline.files[0]?.size || (previousInline?.checked ? Number(previousInline.dataset.size || 0) : 0);
        }
        function syncImage() {
            const file = inline.files[0];
            const retainedImage = previousInline?.checked;
            if (selectedImage !== file) {
                if (imageUrl) URL.revokeObjectURL(imageUrl);
                imageUrl = file && /\.(jpe?g|png)$/i.test(file.name) ? URL.createObjectURL(file) : '';
                selectedImage = file;
                if (imageUrl) inlineThumb.src = imageUrl;
                else inlineThumb.removeAttribute('src');
            }
            inlineThumb.hidden = !imageUrl;
            if (previousThumb) previousThumb.hidden = !retainedImage;
            inlineDisplay.hidden = !file && !retainedImage && !body.value.includes(marker);
            inlineFile.textContent = file ? file.name + ' · ' + bytes(file.size)
                : retainedImage ? previousInline.dataset.name + ' · ' + bytes(imageSize()) : 'Изображение не выбрано';
            const markers = body.value.split(marker).length - 1;
            let error = '';
            if (file && (!file.size || file.size > 10 * 1024 * 1024 || !/\.(jpe?g|png)$/i.test(file.name))) {
                error = 'Выберите изображение JPG или PNG размером не более 10 МиБ.';
            } else if (markers > 1) {
                error = 'В тексте можно оставить только одну отметку {{image}}.';
            } else if (markers && !file && !retainedImage) {
                error = 'Выберите изображение для отметки {{image}} или удалите её.';
            } else if (!markers && (file || retainedImage)) {
                error = 'Добавьте отметку {{image}} в текст или удалите изображение.';
            }
            body.setCustomValidity(error);
            inlineHelp.textContent = error || 'Открытка появится на месте {{image}} в тексте письма. Обычные вложения добавляются отдельно.';
            inlineHelp.classList.toggle('text-danger', !!error);
        }
        inline.addEventListener('change', () => {
            if (inline.files[0]) {
                if (previousInline) previousInline.checked = false;
                ensureMarker();
            }
            sync();
        });
        previousInline?.addEventListener('change', () => {
            if (previousInline.checked) {
                inline.value = '';
                ensureMarker();
            } else if (!inline.files[0]) {
                removeMarker();
            }
            sync();
        });
        compose.querySelector('[data-inline-remove]').addEventListener('click', () => {
            inline.value = '';
            if (previousInline) previousInline.checked = false;
            removeMarker();
            sync();
        });
        body.addEventListener('input', syncImage);
        function sync() {
            if (writable) {
                try {
                    const transfer = new DataTransfer();
                    files.forEach(f => transfer.items.add(f));
                    input.files = transfer.files;
                } catch { writable = false; files = [...input.files]; }
            }
            out.replaceChildren();
            files.forEach((f, index) => {
                const li = document.createElement('li');
                li.className = 'letter-upload';
                li.append(document.createTextNode(f.name + ' · ' + bytes(f.size)));
                if (writable) {
                    const remove = document.createElement('button');
                    remove.type = 'button'; remove.className = 'btn btn-link btn-sm'; remove.textContent = 'Убрать';
                    remove.ariaLabel = 'Убрать ' + f.name;
                    remove.addEventListener('click', () => { files.splice(index, 1); sync(); });
                    li.append(remove);
                }
                out.append(li);
            });
            syncImage();
            const count = files.length + retained().length + (inline.files[0] || previousInline?.checked ? 1 : 0);
            const size = files.reduce((total, f) => total + f.size, 0)
                + retained().reduce((total, f) => total + Number(f.dataset.size || 0), 0) + imageSize();
            let error = '';
            if (count > 10) error = 'Можно приложить не более 10 файлов.';
            else if (files.some(f => !f.size || f.size > 10 * 1024 * 1024)) error = 'Пустые файлы и файлы больше 10 МиБ недопустимы.';
            else if (size > 16 * 1024 * 1024) error = 'Суммарный размер вложений превышает 16 МиБ.';
            else if (files.some(f => !/\.(pdf|jpe?g|png|xlsx|docx|zip)$/i.test(f.name))) error = 'Тип файла не поддерживается.';
            input.setCustomValidity(error);
            status.textContent = error || (count ? 'Файлов: ' + count + ' · ' + bytes(size) : '');
        }
        function add(selected) { files = writable ? files.concat(selected) : selected; sync(); }
        input.addEventListener('change', () => add([...input.files]));
        compose.querySelectorAll('[name=retained]').forEach(box => box.addEventListener('change', sync));
        ['dragover','drop'].forEach(name => drop.addEventListener(name, event => {
            event.preventDefault();
            drop.classList.toggle('is-over', name === 'dragover');
            if (name === 'drop' && writable) add([...event.dataTransfer.files]);
        }));
        drop.addEventListener('dragleave', () => drop.classList.remove('is-over'));
        sync();
        const previewStatus = compose.querySelector('[data-preview-status]');
        let preparing = false, refreshToken = false;
        function previewMessage(message, error = false) {
            previewStatus.hidden = false;
            previewStatus.className = error ? 'flash-message flash-error' : 'cell-meta mb-2';
            previewStatus.textContent = message;
        }
        compose.addEventListener('submit', async event => {
            event.preventDefault();
            if (preparing || importing) {
                if (importing) previewMessage('Дождитесь загрузки получателей из Excel.', true);
                return;
            }
            const total = addressRows().filter(row => row.querySelector('[name=email]').value.trim()
                || row.querySelector('[name=contactName]').value.trim()).length + pastedEmails().length + chosenEmailAddresses().length;
            if (total > 100) {
                previewMessage('Укажите не более 100 получателей. Введённые данные сохранены.', true);
                return;
            }
            // Submit without navigating away; even a rejected multipart or expired session keeps the original DOM and files.
            preparing = true;
            const formData = new FormData(compose);
            const enabled = [...compose.querySelectorAll('input, textarea, select, button')].filter(control => !control.disabled);
            enabled.forEach(control => control.disabled = true);
            previewMessage('Подготавливаю письма…');
            try {
                if (refreshToken) {
                    const editorUrl = new URL(compose.action);
                    editorUrl.pathname = editorUrl.pathname.replace(/\/preview$/, '');
                    const editor = await fetch(editorUrl, {credentials: 'same-origin', cache: 'no-store'});
                    const documentToken = new DOMParser().parseFromString(await editor.text(), 'text/html');
                    const token = documentToken.querySelector('meta[name=csrf-token]')?.content;
                    const header = documentToken.querySelector('meta[name=csrf-header]')?.content;
                    if (!editor.ok || editor.redirected || !token || !header) {
                        previewMessage('Войдите в EngFlow в другой вкладке и повторите. Форма и файлы сохранены.', true);
                        return;
                    }
                    document.querySelector('meta[name=csrf-token]').content = token;
                    document.querySelector('meta[name=csrf-header]').content = header;
                    const csrf = compose.querySelector('[name=_csrf]');
                    if (csrf) {
                        csrf.value = token;
                        formData.set('_csrf', token);
                    }
                    refreshToken = false;
                }
                const response = await fetch(compose.action, {method: 'POST', body: formData, credentials: 'same-origin',
                    headers: {...csrfHeaders(), 'X-Letter-Preview': '1'}, cache: 'no-store'});
                const url = new URL(response.url);
                const base = new URL(compose.action).pathname.replace(/\/preview$/, '');
                if (response.ok && response.redirected && url.origin === location.origin && url.pathname.startsWith(base + '/')
                    && /^[a-f0-9-]{36}$/i.test(url.pathname.slice(base.length + 1))) {
                    location.assign(url.href);
                    return;
                }
                refreshToken = response.status === 403 || url.pathname.endsWith('/login');
                const failure = new DOMParser().parseFromString(await response.text(), 'text/html');
                const detail = failure.querySelector('.flash-message.flash-error')?.textContent?.trim();
                previewMessage((detail || (response.status === 403 || url.pathname.endsWith('/login')
                    ? 'Сессия истекла или доступ ограничен. Войдите в EngFlow в другой вкладке.'
                    : 'Не удалось подготовить письма (HTTP ' + response.status + ').')) + ' Форма и выбранные файлы сохранены.', true);
            } catch {
                previewMessage('Не удалось связаться с сервером. Форма и выбранные файлы сохранены. Повторите после восстановления связи.', true);
            } finally {
                preparing = false;
                enabled.forEach(control => control.disabled = false);
            }
        });
    }
    const page = document.querySelector('[data-batch]');
    if (!page) return;
    const start = document.querySelector('#letter-start'), activeKey = 'engflow:letters:run:' + page.dataset.id;
    function remember(value) { try { if (value) sessionStorage.setItem(activeKey, 'yes'); else sessionStorage.removeItem(activeKey); } catch { /* manual mode */ } }
    function remembered() { try { return sessionStorage.getItem(activeKey) === 'yes'; } catch { return false; } }
    if (start) {
        const boxes = [...document.querySelectorAll('[form=letter-start][name=selected]')];
        const count = () => {
            const chosen = boxes.filter(box => box.checked).length;
            const button = start.querySelector('button');
            button.disabled = !chosen;
            button.textContent = 'Отправить выбранные письма (' + chosen + ')';
        };
        boxes.forEach(box => box.addEventListener('change', count));
        count();
        start.addEventListener('submit', event => {
            if (!boxes.some(box => box.checked)) { event.preventDefault(); return; }
            remember(true);
            start.querySelector('button').disabled = true;
        });
    }
    let switchToken = 0;
    page.querySelectorAll('[data-preview]').forEach(link => link.addEventListener('click', async event => {
        if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey || event.button) return;
        event.preventDefault();
        const token = ++switchToken;
        try {
            const response = await fetch(link.dataset.preview, {credentials: 'same-origin', cache:'no-store'});
            if (!response.ok || response.redirected) throw Error();
            const fragment = new DOMParser().parseFromString(await response.text(), 'text/html').querySelector('[data-current-message]');
            if (!fragment) throw Error();
            if (token !== switchToken) return;
            page.querySelector('[data-current-message]').replaceWith(fragment);
            page.querySelectorAll('[data-preview]').forEach(a => {
                a.closest('li').classList.toggle('is-current', a === link);
                if (a === link) a.setAttribute('aria-current', 'true'); else a.removeAttribute('aria-current');
            });
        } catch { if (token === switchToken) location.assign(link.href); }
    }));
    if (page.dataset.state !== 'RUNNING') { remember(false); return; }
    const run = page.querySelector('[data-run]'), help = page.querySelector('[data-dispatch-message]');
    let rev = page.dataset.revision, active = false;
    async function loop() {
        if (active) return;
        active = true;
        remember(true);
        run.hidden = true;
        while (active) {
            try {
                const headers = {'Content-Type':'application/x-www-form-urlencoded', 'X-Letter-Progress':'1', 'Accept':'application/json'};
                headers[document.querySelector('meta[name=csrf-header]').content] = document.querySelector('meta[name=csrf-token]').content;
                const response = await fetch(page.dataset.next, {method:'POST', headers,
                    body:new URLSearchParams({revision:rev}), credentials:'same-origin', cache:'no-store'});
                if (!response.ok || response.redirected || !response.headers.get('Content-Type')?.includes('application/json')) throw Error();
                const data = await response.json();
                if (!active) return;
                rev = String(data.revision);
                run.elements.revision.value = rev;
                const progress = page.querySelector('progress');
                if (progress && data.total > 0) { progress.max = data.total; progress.value = data.processed; }
                page.querySelector('[data-progress-text]').textContent = 'Обработано: ' + data.processed + ' из ' + data.total + ' · Принято SMTP: ' + data.accepted;
                for (const row of data.statuses) {
                    const tr = page.querySelector('[data-status-row="' + Number(row.position) + '"]');
                    if (!tr) continue;
                    tr.querySelector('[data-smtp]').textContent = row.smtp;
                    tr.querySelector('[data-copy]').textContent = row.copy;
                    tr.querySelector('[data-issue]').textContent = row.issue || '';
                }
                if (data.state !== 'RUNNING') { remember(false); location.replace(page.dataset.detail); return; }
                await new Promise(resolve => setTimeout(resolve, 750));
            } catch {
                active = false; remember(false); run.hidden = false;
                help.textContent = 'Не удалось получить результат. Обновите страницу и проверьте состояния перед продолжением.';
            }
        }
    }
    run.addEventListener('submit', event => { event.preventDefault(); loop(); });
    page.querySelector('[data-stop]').addEventListener('submit', () => { active = false; remember(false); });
    if (remembered()) loop();
})();
