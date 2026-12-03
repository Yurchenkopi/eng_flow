document.addEventListener('click', event => {
    const cell = event.target.closest('.selection-cell,.configuration-parent td:first-child');
    if (cell) {
        event.stopPropagation();
        if (event.target === cell) {
            const checkbox = cell.querySelector('input[type=checkbox]:not(:disabled)');
            if (checkbox) {
                checkbox.checked = !checkbox.checked;
                checkbox.dispatchEvent(new Event('change', {bubbles: true}));
            }
        }
        return;
    }
    const row = event.target.closest('.data-row-clickable,[data-href].clickable-row');
    if (row && row.dataset.href && !event.target.closest('a,button,input,select,textarea,label,[data-no-row-click]')) {
        window.location.href = row.dataset.href;
    }
});
function selectedBoxes(selector) {
    return [...document.querySelectorAll(selector)].filter(box => !box.disabled);
}
function updateTableActions() {
    document.querySelectorAll('[data-select-all]').forEach(all => {
        const boxes = selectedBoxes(all.dataset.selectAll);
        const count = boxes.filter(box => box.checked).length;
        all.checked = boxes.length > 0 && count === boxes.length;
        all.indeterminate = count > 0 && count < boxes.length;
        all.disabled = boxes.length === 0;
    });
    document.querySelectorAll('[data-enable-selection]').forEach(button => {
        button.disabled = !selectedBoxes(button.dataset.enableSelection).some(box => box.checked);
    });
}
document.querySelectorAll('[data-select-all]').forEach(all => {
    all.addEventListener('change', () => {
        const checked = all.checked;
        selectedBoxes(all.dataset.selectAll).forEach(box => {
            box.checked = checked;
            box.dispatchEvent(new Event('change', {bubbles: true}));
        });
        updateTableActions();
    });
});
document.addEventListener('change', updateTableActions);
document.querySelectorAll('form[data-confirm],form[data-copy-selection]').forEach(form => {
    form.addEventListener('submit', event => {
        const selector = form.dataset.copySelection;
        const formBoxes = [...form.elements].filter(element => element.type === 'checkbox');
        const boxes = selector ? selectedBoxes(selector).filter(box => box.checked)
            : formBoxes.filter(box => box.checked);
        const requiresSelection = Boolean(selector) || formBoxes.length > 0;
        if ((requiresSelection && !boxes.length) || (form.dataset.confirm && !window.confirm(form.dataset.confirm))) {
            event.preventDefault();
            return;
        }
        if (selector) {
            form.querySelectorAll('[data-copied-selection]').forEach(input => input.remove());
            boxes.forEach(box => {
                const input = document.createElement('input');
                input.type = 'hidden';
                input.name = box.name;
                input.value = box.value;
                input.dataset.copiedSelection = '';
                form.appendChild(input);
            });
        }
    });
});
updateTableActions();
