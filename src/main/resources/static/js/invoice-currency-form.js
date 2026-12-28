(() => {
    const form = document.getElementById('invoice-form');
    if (!form) return;
    const currency = form.querySelector('#invoice-currency');
    const section = form.querySelector('[data-invoice-exchange-fields]');
    const rate = section.querySelector('#exchangeRate');
    const date = section.querySelector('#exchangeRateDate');
    function showRate() {
        section.hidden = currency.value === 'RUB';
        rate.disabled = section.hidden;
        date.disabled = section.hidden;
        rate.required = !section.hidden && Boolean(date.value);
        date.required = !section.hidden && Boolean(rate.value);
    }
    showRate();
    currency.addEventListener('change', () => {
        // A rate belongs to its original currency. Never silently carry it over.
        rate.value = '';
        date.value = '';
        showRate();
    });
    rate.addEventListener('input', showRate);
    date.addEventListener('input', showRate);
    form.addEventListener('submit', event => {
        if (form.dataset.hasPrices === 'true' && currency.value !== currency.dataset.original
            && !window.confirm('Изменить валюту счета? Числовые значения цен останутся без конвертации.')) event.preventDefault();
    });
})();
