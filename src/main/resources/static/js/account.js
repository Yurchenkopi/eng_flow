(() => {
    const globalToggle = document.querySelector('.app-menu-toggle');
    const globalPanel = document.getElementById('app-menu');
    const showNavigation = open => globalToggle?.setAttribute('aria-expanded', String(open));
    globalToggle?.addEventListener('click', () => showNavigation(globalToggle.getAttribute('aria-expanded') === 'false'));
    document.addEventListener('click', event => {
        if (!globalPanel?.contains(event.target) && !globalToggle?.contains(event.target)) showNavigation(false);
    });
    document.addEventListener('keydown', event => {
        if (event.key === 'Escape' && globalToggle?.getAttribute('aria-expanded') === 'true') {
            showNavigation(false);
            globalToggle.focus();
        }
    });
    const toggle = document.querySelector('.account-toggle');
    const panel = document.getElementById('account-panel');
    if (!toggle || !panel) return;
    const menu = toggle.parentElement;
    const show = open => {
        panel.hidden = !open;
        toggle.setAttribute('aria-expanded', String(open));
        if (open) {
            panel.style.right = '0';
            const bounds = panel.getBoundingClientRect();
            if (bounds.left < 8) panel.style.right = (bounds.left - 8) + 'px';
            panel.style.maxHeight = Math.max(100, innerHeight - bounds.top - 10) + 'px';
        }
    };
    toggle.onclick = () => show(panel.hidden);
    document.addEventListener('click', event => { if (!menu.contains(event.target)) show(false); });
    document.addEventListener('focusin', event => { if (!menu.contains(event.target)) show(false); });
    window.addEventListener('resize', () => { if (!panel.hidden) show(true); });
    menu.addEventListener('keydown', event => {
        if (event.key === 'Escape') {
            show(false);
            toggle.focus();
        }
        if (['ArrowDown','ArrowUp'].includes(event.key)) {
            event.preventDefault();
            show(true);
            const items = [...panel.querySelectorAll('.dropdown-item')];
            const index = items.indexOf(document.activeElement);
            const next = event.key === 'ArrowDown' ? index + 1 : (index < 0 ? -1 : index - 1);
            items[(next + items.length) % items.length].focus();
        }
    });
})();
