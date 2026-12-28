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
    if (row?.dataset.href && !event.defaultPrevented && !event.target.closest(
        'a,button,input,select,textarea,label,details,summary,[contenteditable],[role=button],[role=link],[data-no-row-click]'
    ) && !window.getSelection()?.toString()) {
        window.location.href = row.dataset.href;
    }
});
document.addEventListener('keydown', event => {
    if (event.key === 'Enter' && !event.repeat && event.target.matches('tr[data-href][tabindex]')) {
        event.preventDefault();
        location.assign(event.target.dataset.href);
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
    root.querySelectorAll('a[data-row-link][href]').forEach(link => {
        const row = link.closest('tr');
        row.dataset.href = link.href;
        row.classList.add('data-row-clickable');
    });
    root.querySelectorAll('tr[data-href]').forEach(row => row.tabIndex = 0);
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
    root.querySelectorAll('form[data-confirm]:not([data-status-on]):not([data-status-off]),form[data-copy-selection]').forEach(form => {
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

// Keep native summary activation and position panels outside table overflow.
(() => {
    const menus = '.context-picker, .configuration-status';
    const opened = () => document.querySelectorAll(':is(' + menus + ')[open]');
    function position(menu) {
        const panel = menu.querySelector('.context-options, .status-detail');
        if (!panel) return;
        const anchor = menu.querySelector('summary').getBoundingClientRect();
        const width = document.documentElement.clientWidth;
        const height = document.documentElement.clientHeight;
        const below = height - anchor.bottom - 12;
        const above = anchor.top - 12;
        panel.style.maxWidth = Math.min(width - 16, menu.closest('main')?.clientWidth || width) + 'px';
        const up = above > below && panel.scrollHeight > below;
        panel.style.maxHeight = Math.min(height - 16, Math.max(140, up ? above : below)) + 'px';
        panel.style.left = Math.max(8, Math.min(anchor.left, width - panel.offsetWidth - 8)) + 'px';
        const top = up ? anchor.top - panel.offsetHeight - 4 : anchor.bottom + 4;
        panel.style.top = Math.max(8, Math.min(top, height - panel.offsetHeight - 8)) + 'px';
    }
    document.addEventListener('toggle', event => {
        const menu = event.target;
        if (!menu.matches(menus) || !menu.open) return;
        opened().forEach(other => {
            if (other !== menu) other.open = false;
        });
        position(menu);
    }, true);
    document.addEventListener('click', event => {
        const mode = event.target.closest('[data-open-context]');
        const picker = mode?.closest('.workspace-context').querySelector('.context-picker');
        if (picker) picker.open = !picker.open;
        opened().forEach(menu => {
            if (menu === picker) return;
            if (!menu.contains(event.target)) menu.open = false;
        });
    }, true);
    document.addEventListener('keydown', event => {
        if (event.key !== 'Escape') return;
        opened().forEach(menu => {
            menu.open = false;
            menu.querySelector('summary').focus();
        });
    });
    const reposition = () => opened().forEach(position);
    window.addEventListener('resize', reposition);
    document.addEventListener('scroll', reposition, {capture: true, passive: true});
})();

// Use the visible space on either side of editor search fields.
(() => {
    const panels = document.querySelectorAll('.editor-page .autocomplete :is(.autocomplete-results,.autocomplete-menu)');
    if (!panels.length) return;
    function reposition() {
        for (const panel of panels) {
            if (!panel.getClientRects().length) continue;
            const field = panel.closest('.autocomplete');
            const anchor = field.getBoundingClientRect();
            const below = document.documentElement.clientHeight - anchor.bottom - 8;
            const above = anchor.top - 8;
            const openAbove = above > below && panel.scrollHeight > below;
            field.toggleAttribute('data-open-above', openAbove);
            field.style.setProperty('--autocomplete-room', Math.max(0, openAbove ? above : below) + 'px');
        }
    }

    const observer = new MutationObserver(reposition);
    for (const panel of panels) {
        observer.observe(panel, {attributes: true, attributeFilter: ['class', 'hidden', 'style'], childList: true});
    }
    reposition();
    window.addEventListener('resize', reposition);
    document.addEventListener('scroll', reposition, {capture: true, passive: true});
})();

document.addEventListener('change', event => {
    const control = event.target;
    const form = control.form;
    if (!control.matches('select,input[type=date]') || !form?.matches('[data-auto-filter]') || !form.reportValidity()) return;
    const search = form.querySelector('input[type=search]');
    const data = new FormData(form);
    if (search) data.set(search.name, search.defaultValue);
    const url = new URL(form.action, location.href);
    url.search = new URLSearchParams(data).toString();
    location.assign(url);
});
