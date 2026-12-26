(() => {
    const form = document.getElementById('preferences');
    const {accent, compact, darkHeader, pageSize, scheme, style} = form.elements;
    const custom = document.getElementById('custom');
    const sheet = document.getElementById('interface-theme');
    const error = document.getElementById('contrast');

    function contrast(hex) {
        const [red, green, blue] = hex.slice(1).match(/../g).map(pair => {
            const c = parseInt(pair, 16) / 255;
            return c <= .04045 ? c / 12.92 : ((c + .055) / 1.055) ** 2.4;
        });
        return 1.05 / (.05 + .2126 * red + .7152 * green + .0722 * blue);
    }

    function preview(event) {
        const selected = form.querySelector('[name=scheme]:checked');
        if (event?.target.name === 'scheme') darkHeader.value = selected.dataset.dark;
        accent.disabled = !custom.checked;
        if (accent.disabled) accent.value = selected.dataset.accent;
        const invalid = custom.checked && contrast(accent.value) < 4.5;
        error.textContent = invalid ? 'Выберите более тёмный цвет. Контраст с белым должен быть не ниже 4,5 к 1.' : '';
        accent.setCustomValidity(error.textContent);
        const palette = selected.closest('label').querySelector('.scheme-sample').style.cssText;
        const header = darkHeader.value === 'true' ? '--top:#202D3D;--top-text:#F0F4F8;' : '--top:white;--top-text:var(--text);';
        const density = compact.value === 'true' ? '--row-height:30px;--cell-y:2px;--row-control:25px;' : '';
        const color = custom.checked && !invalid ? '--accent:' + accent.value + ';' : '';
        sheet.dataset.interfaceStyle = style.value;
        sheet.dataset.darkHeader = darkHeader.value;
        sheet.textContent = ':root{' + palette + header + density + color + '}';
        form.querySelectorAll('[data-density]').forEach(cell => cell.textContent = compact.selectedOptions[0].text);
        form.querySelectorAll('[data-size]').forEach(cell => cell.textContent = pageSize.value);
    }

    form.addEventListener('input', preview);
    document.getElementById('defaults').onclick = () => {
        scheme.value = 'STEEL_BLUE';
        style.value = 'PRECISION';
        darkHeader.value = compact.value = 'false';
        custom.checked = false;
        pageSize.value = '25';
        preview();
    };
})();
