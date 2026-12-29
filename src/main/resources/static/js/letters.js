(() => {
    'use strict';
    const compose = document.querySelector('[data-compose]');
    if (compose) {
        const list = compose.querySelector('[data-address-list]');
        const make = () => {
            const row = list.firstElementChild.cloneNode(true);
            row.querySelectorAll('input').forEach(input => input.value = '');
            list.append(row);
            row.querySelector('input').focus();
        };
        compose.querySelector('[data-add-address]').addEventListener('click', make);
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
