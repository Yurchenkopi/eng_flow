// Decimal arithmetic for quantities in editable forms. The server supplies the allowed step;
// scale 4 is used only for lossless arithmetic. Never coerce an off-step input into a valid one.
window.EngFlowQuantity = (() => {
    'use strict';
    const scale = 10000n;
    function parse(raw) {
        const s = String(raw ?? '').trim();
        if (!s || s.length > 64) return null;
        const match = /^(\d*)(?:[.,](\d*))?(?:e([+-]?\d+))?$/i.exec(s);
        if (!match || !(match[1] || match[2])) return null;
        const n = BigInt((match[1] || '') + (match[2] || ''));
        const offset = 4 + Number(match[3] || 0) - (match[2] || '').length;
        if (Math.abs(offset) > 68) return null;
        const power = 10n ** BigInt(Math.abs(offset));
        return offset >= 0 ? n * power : (n % power === 0n ? n / power : null);
    }
    function text(n) {
        const part = (n % scale).toString().padStart(4, '0').replace(/0+$/, '');
        return (n / scale).toString() + (part ? '.' + part : '');
    }
    function total(inputs) {
        let n = 0n;
        for (const input of inputs) {
            if (input.validity.badInput) return null;
            const value = input.value ? parse(input.value) : 0n;
            if (value === null) return null;
            n += value;
        }
        return n;
    }
    const display = n => n === null ? '—' : text(n).replace('.', ',');
    return {parse, text, total, display};
})();
