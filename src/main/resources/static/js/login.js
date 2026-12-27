(() => {
    const field = document.getElementById('password');
    const toggle = document.querySelector('.login-toggle');
    toggle.hidden = false;
    toggle.addEventListener('click', () => {
        const show = field.type === 'password';
        field.type = show ? 'text' : 'password';
        toggle.setAttribute('aria-pressed', String(show));
        toggle.title = show ? 'Скрыть пароль' : 'Показать пароль';
    });
})();
