(() => {
    document.querySelectorAll('details[data-status-menu]').forEach(menu => {
        const input = menu.querySelector('[data-status-toggle]');
        if (!input) return;
        const restore = () => {
            input.checked = input.defaultChecked;
            input.indeterminate = input.dataset.statusMixed === 'true';
        };
        restore();
        const on = menu.querySelector('form[data-status-on]');
        const off = menu.querySelector('form[data-status-off]');
        input.disabled = input.checked ? !off : !on;
        input.addEventListener('change', () => {
            const target = input.checked ? on : off;
            restore(); // The server, not the click, commits this transition.
            if (target) target.requestSubmit();
        });
        [on, off].filter(Boolean).forEach(form => form.addEventListener('submit', event => {
            if (!window.confirm(form.dataset.confirm)) {
                event.preventDefault();
                restore();
            }
        }));
        document.addEventListener('click', event => {
            if (menu.open && !menu.contains(event.target)) menu.open = false;
        });
        menu.addEventListener('keydown', event => {
            if (event.key === 'Escape' && menu.open) {
                menu.open = false;
                menu.querySelector('summary').focus();
            }
        });
    });
})();
