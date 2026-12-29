(() => {
    const form = document.getElementById('template-editor');
    if (!form) return;
    const fields = ['name', 'format', 'subject', 'body', 'purpose', 'preferred'];
    const snapshot = () => JSON.stringify(fields.map(name => {
        const input = form.elements.namedItem(name);
        return input.type === 'checkbox' ? input.checked : input.value;
    }));
    const persisted = document.querySelector('[data-persisted]')?.dataset;
    const empty = ['', 'HTML', '', '', form.dataset.defaultPurpose, false];
    const baseline = form.dataset.previewed !== 'true' ? snapshot() :
        JSON.stringify(persisted ? fields.map(key => key === 'preferred' ? persisted[key] === 'true' :
            persisted[key].replace(/\r\n?/g, '\n')) : empty);
    let leaving = false;
    const dirty = () => !leaving && snapshot() !== baseline;
    // Dynamic comparisons also catch caret insertions made by the shared variable toolbar.
    document.addEventListener('click', event => {
        const link = event.target.closest('a[href]');
        if (!link || link.target === '_blank' || event.defaultPrevented || event.button !== 0 ||
            event.ctrlKey || event.metaKey || event.altKey || event.shiftKey || !dirty()) return;
        if (window.confirm('Покинуть редактор без сохранения изменений шаблона?')) {
            leaving = true;
        } else {
            event.preventDefault();
        }
    });
    form.addEventListener('submit', () => { leaving = true; });
    window.addEventListener('beforeunload', event => {
        if (!dirty()) return;
        event.preventDefault();
        event.returnValue = '';
    });
    window.addEventListener('pageshow', () => { leaving = false; });
})();
