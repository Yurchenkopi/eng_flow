document.querySelectorAll('[data-project-cost-toggle]').forEach(button => {
    const group = document.getElementById(button.getAttribute('aria-controls'));
    if (!group) return;
    button.addEventListener('click', () => {
        group.hidden = !group.hidden;
        button.setAttribute('aria-expanded', String(!group.hidden));
        button.setAttribute('aria-label', (group.hidden ? 'Раскрыть проект ' : 'Свернуть проект ') + button.dataset.projectName);
    });
});

// Keep explanations in the viewport, outside the table's scrolling container.
let currentCostInfo = null;
document.querySelectorAll('[data-register-cost-info]').forEach(button => {
    if (!window.bootstrap?.Popover) return; // The native title and accessible label remain.
    const reason = button.title;
    button.removeAttribute('title');
    const popover = new bootstrap.Popover(button, {
        content: reason, trigger: 'manual', placement: 'auto', container: 'body',
        customClass: 'register-cost-popover', animation: false
    });
    function show() {
        if (currentCostInfo && currentCostInfo.button !== button) currentCostInfo.popover.hide();
        currentCostInfo = {button, popover};
        popover.show();
    }
    function hide() {
        popover.hide();
        if (currentCostInfo?.button === button) currentCostInfo = null;
    }
    button.addEventListener('mouseenter', show);
    button.addEventListener('mouseleave', () => { if (document.activeElement !== button) hide(); });
    button.addEventListener('focus', show);
    button.addEventListener('click', show);
    button.addEventListener('blur', hide);
});
document.addEventListener('pointerdown', event => {
    if (currentCostInfo && !currentCostInfo.button.contains(event.target)) {
        currentCostInfo.popover.hide();
        currentCostInfo = null;
    }
});
document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && currentCostInfo) {
        currentCostInfo.popover.hide();
        currentCostInfo = null;
    }
});
