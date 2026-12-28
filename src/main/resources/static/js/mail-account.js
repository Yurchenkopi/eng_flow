(() => {
    const selector = document.getElementById('provider');
    if (!selector) return;
    const show = () => document.querySelectorAll('[data-mail-profile]').forEach(row => {
        row.hidden = row.dataset.mailProfile !== selector.value;
    });
    selector.addEventListener('change', show);
    show();

    const forms = [...document.querySelectorAll('form[data-mail-operation]')];
    const progress = document.getElementById('mail-progress');
    const buttons = forms.map(form => form.querySelector('button')).filter(Boolean);
    let busy = false;
    forms.forEach(form => form.addEventListener('submit', event => {
        if (busy) {
            event.preventDefault();
            return;
        }
        busy = true;
        buttons.forEach(button => {
            if (!button.disabled) {
                button.dataset.mailBusy = 'true';
                button.disabled = true;
            }
        });
        if (progress) {
            progress.hidden = false;
            progress.textContent = form.dataset.mailOperation;
        }
    }));
    window.addEventListener('pageshow', () => {
        busy = false;
        buttons.forEach(button => {
            if (button.dataset.mailBusy) {
                delete button.dataset.mailBusy;
                button.disabled = false;
            }
        });
        if (progress) progress.hidden = true;
    });
})();
