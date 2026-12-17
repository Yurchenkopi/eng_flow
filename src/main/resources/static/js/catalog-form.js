
const form = document.getElementById('catalog-form');
const supplierRows = document.getElementById('supplier-rows');
function renumberSuppliers() {
    supplierRows.querySelectorAll('.supplier-row').forEach((row, index) => {
        row.querySelectorAll('input,select').forEach(input => {
            const field = input.dataset.field || input.name.replace(/^suppliers\[\d+\]\./, '');
            input.name = 'suppliers[' + index + '].' + field;
        });
    });
}
document.getElementById('add-supplier').onclick = () => {
    supplierRows.append(document.getElementById('supplier-template').content.cloneNode(true));
    renumberSuppliers();
};
form.addEventListener('click', event => {
    if (event.target.classList.contains('remove-row')) {
        event.target.parentElement.closest('.supplier-row, #analog-rows > div').remove();
        renumberSuppliers();
    }
});
function selectMaker(maker) {
    document.getElementById('maker-search').setCustomValidity('');
    document.getElementById('manufacturerId').value = maker.id;
    document.getElementById('manufacturer').value = '';
    document.getElementById('newManufacturerName').value = '';
    document.getElementById('newManufacturerShortName').value = '';
    document.getElementById('maker-search').value = maker.shortName || maker.name;
}
document.getElementById('clear-maker').onclick = () => {
    selectMaker({id: '', name: ''});
};
function autocomplete(inputId, resultsId, url, accept, exclude) {
    const input = document.getElementById(inputId);
    const results = document.getElementById(resultsId);
    let timer;
    let version = 0;
    input.addEventListener('input', () => {
        clearTimeout(timer);
        const request = ++version;
        const query = input.value.trim();
        results.classList.add('d-none');
        if (!query) return;
        timer = setTimeout(async () => {
            const response = await fetch(url + encodeURIComponent(query));
            if (!response.ok) return;
            const items = await response.json();
            if (request !== version) return;
            results.replaceChildren();
            items.filter(item => !exclude(item)).forEach(item => {
                const button = document.createElement('button');
                button.type = 'button';
                button.className = 'autocomplete-option';
                button.textContent = [item.designation, item.name, item.shortName, item.manufacturer].filter(Boolean).join(' · ');
                button.onclick = () => {
                    accept(item);
                    results.classList.add('d-none');
                };
                results.append(button);
            });
            results.classList.remove('d-none');
        }, 200);
    });
}
autocomplete('maker-search', 'maker-results', '/catalog-items/manufacturers?query=', selectMaker, () => false);
autocomplete('analog-search', 'analog-results', '/catalog-items/search?query=', item => {
    const row = document.createElement('div');
    row.className = 'd-flex gap-2 align-items-center mb-2';
    const hidden = document.createElement('input');
    hidden.type = 'hidden';
    hidden.name = 'analogIds';
    hidden.value = item.id;
    const label = document.createElement('span');
    label.className = 'flex-grow-1';
    label.textContent = [item.designation, item.name, item.manufacturer].filter(Boolean).join(' · ');
    const remove = document.createElement('button');
    remove.type = 'button';
    remove.className = 'btn btn-sm btn-outline-danger remove-row';
    remove.textContent = 'Удалить';
    row.append(hidden, label, remove);
    document.getElementById('analog-rows').append(row);
    document.getElementById('analog-search').value = '';
}, item => String(item.id) === document.getElementById('current-item-id').value
    || [...form.querySelectorAll('[name="analogIds"]')].some(input => input.value === String(item.id)));
document.getElementById('confirm-maker').onclick = async () => {
    const name = document.getElementById('new-maker-name').value.trim();
    const shortName = document.getElementById('new-maker-short').value.trim();
    if (!name) return;
    const normalize = value => value.trim().replace(/\s+/g, ' ').toLowerCase();
    const queries = [name, shortName].filter(Boolean);
    const responses = await Promise.all(queries.map(query => fetch('/catalog-items/manufacturers?all=true&query=' + encodeURIComponent(query))));
    if (responses.some(response => !response.ok)) return;
    const lists = await Promise.all(responses.map(response => response.json()));
    const matches = [...new Map(lists.flat().map(item => [item.id, item])).values()]
        .filter(item => queries.some(query => [item.name, item.shortName].some(value => normalize(value) === normalize(query))));
    const box = document.getElementById('maker-matches');
    box.replaceChildren();
    function close() {
        bootstrap.Modal.getInstance(document.getElementById('maker-modal')).hide();
    }
    if (matches.length) {
        const message = document.createElement('p');
        message.textContent = 'Совпадающие организации. Выберите организацию, ей будет добавлена роль производителя при сохранении изделия.';
        box.append(message);
        matches.forEach(item => {
            const button = document.createElement('button');
            button.type = 'button';
            button.className = 'btn btn-outline-primary btn-sm m-1';
            button.textContent = item.name + (item.shortName ? ' · ' + item.shortName : '');
            button.disabled = item.canUse === false;
            if (button.disabled) button.textContent += ' · роль производителя добавляет администратор';
            button.onclick = () => { selectMaker(item); close(); };
            box.append(button);
        });
        return;
    }
    selectMaker({id: '', name: shortName || name});
    document.getElementById('newManufacturerName').value = name;
    document.getElementById('newManufacturerShortName').value = shortName;
    close();
};
document.addEventListener('click', event => {
    if (!event.target.closest('.autocomplete')) {
        document.querySelectorAll('.autocomplete-results').forEach(results => results.classList.add('d-none'));
    }
});

document.getElementById('maker-search').addEventListener('input', event => {
    document.getElementById('manufacturerId').value = '';
    document.getElementById('manufacturer').value = '';
    document.getElementById('newManufacturerName').value = '';
    document.getElementById('newManufacturerShortName').value = '';
    event.target.setCustomValidity(event.target.value.trim() ? 'Выберите производителя из списка или создайте его' : '');
});
