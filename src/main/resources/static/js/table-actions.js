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
        const selected = selectedBoxes(button.dataset.enableSelection).filter(box => box.checked);
        button.disabled = selected.length === 0
            || (button.hasAttribute('data-require-archived') && !selected.every(box => box.dataset.archived === 'true'));
    });
}

document.addEventListener('change', updateTableActions);

updateTableActions();

document.querySelectorAll('[data-directory-return]').forEach(input => {
    const path = location.pathname.startsWith('/catalog-items') ? '/catalog-items' : '/organizations';
    input.value = location.pathname === path ? location.pathname + location.search : path;
});
function directoryCount() {
    const count = document.querySelectorAll('.directory-select:checked').length;
    document.querySelectorAll('[data-directory-count]').forEach(label => label.textContent = 'Выбрано: ' + count);
}
document.addEventListener('change', directoryCount);
directoryCount();

// External controls lose their action when the corresponding form is unavailable.

function bindTableActions(root = document) {
    root.querySelectorAll('[data-select-all]').forEach(all => {
        all.addEventListener('change', () => {
            const checked = all.checked;
            selectedBoxes(all.dataset.selectAll).forEach(box => {
                box.checked = checked;
                box.dispatchEvent(new Event('change', {bubbles: true}));
            });
            updateTableActions();
        });
    });
    root.querySelectorAll('form[data-confirm],form[data-copy-selection]').forEach(form => {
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
    root.querySelectorAll('button[form],input[form],select[form],textarea[form]').forEach(control => {
        if (!document.getElementById(control.getAttribute('form'))) {
            if (control.matches('.procurement-check') && document.getElementById('configuration-cost')) return;
            control.disabled = true;
            if (control.tagName === 'BUTTON') control.hidden = true;
        }
    });
    root.querySelectorAll('[data-context-picker]').forEach(form => {
        const choices = [...form.querySelectorAll('[data-context-line]')];
        form.querySelector('[data-context-all]').addEventListener('click', () => choices.forEach(box => box.checked = true));
        form.querySelector('[data-context-none]')?.addEventListener('click', () => choices.forEach(box => box.checked = false));
        form.addEventListener('submit', () => {
            form.elements.contractLineIds.value = choices.filter(box => box.checked).map(box => box.value).join(',');
        });
    });
    updateTableActions();
}

bindTableActions();
