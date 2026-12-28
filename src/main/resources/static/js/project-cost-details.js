document.querySelectorAll('[data-project-cost-toggle]').forEach(button => {
    const row = document.getElementById(button.getAttribute('aria-controls'));
    if (!row) return;
    button.addEventListener('click', () => {
        row.hidden = !row.hidden;
        button.setAttribute('aria-expanded', String(!row.hidden));
        button.setAttribute('aria-label', row.hidden
            ? 'Показать стоимость по договорам' : 'Скрыть стоимость по договорам');
    });
});
