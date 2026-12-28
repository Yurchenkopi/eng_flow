(() => {
    const toolbar = document.getElementById('invoice-mail-selection');
    if (!toolbar) return;
    const table = toolbar.closest('.workspace-panel').querySelector('.invoice-registry-table');
    const boxes = [...table.querySelectorAll('.invoice-mail-check:enabled')];
    const count = document.getElementById('invoice-mail-count');
    const update = () => {
        const selected = boxes.reduce((n, box) => n + Number(box.checked), 0);
        toolbar.hidden = selected === 0;
        count.textContent = selected ? 'Выбрано счетов: ' + selected : '';
    };
    table.addEventListener('change', update);
    toolbar.querySelector('[data-clear-invoices]').addEventListener('click', () => {
        boxes.forEach(box => box.checked = false);
        // Notify the shared select-all and enable-selection controls once.
        boxes[0]?.dispatchEvent(new Event('change', {bubbles: true}));
        table.querySelector('[data-select-all]')?.focus({preventScroll: true});
    });
    window.addEventListener('pageshow', () => {
        // Browsers can restore checkbox states when returning from the editor.
        boxes[0]?.dispatchEvent(new Event('change', {bubbles: true}));
    });
    update();
})();
