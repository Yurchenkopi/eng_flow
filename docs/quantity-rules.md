# Количества изделий

Единица берётся из каталога, не из отправленной формы. С миграции 048 шаг хранится в `measurement_units.quantity_step` и проверяется через `MeasurementUnit.isValidQuantity`; администратор управляет единицами (см. [measurement-units.md](measurement-units.md)). По умолчанию «шт.» / «шт» = 1, «м» и «кг» = 0,1, остальные = 0,0001. Дробные нули не меняют значения. Точность хранения в БД не определяет шаг ввода.

При выборе изделия автопоиск передаёт серверное значение шага во все строки
распределения; новые строки наследуют тот же шаг. Смена единицы не округляет введённые
значения. Для аналога используется его собственная единица. Для запросов, закупок,
счетов, приходов, актов и накладных шаг также получается от исходной позиции.
Нулевое количество разрешено только там, где оно означает пропуск строки/остатка;
при сохранении проверяются кратность, доступные остатки и доменные ограничения.

## Проверка истории без изменения данных (PostgreSQL)

Для схемы 048 и новее, только в режиме чтения. Запрос ищет количества, нарушающие текущий шаг, в том числе покрытия RFQ и исторические ссылки на единицы. В каталожных документах используется нынешняя единица исходной позиции; для снимка запроса и аудита удаления — сохранённый ID единицы (миграция 048 восстанавливает его там, где исходная связь достоверна). Строки с неразрешимым ID показываются с NULL allowed_step для ручной проверки, а не как автоматически ошибочные. Нулевая величина допустима для покрытия и начала интервала RFQ. Лазерные строки независимы от каталога. Пустой результат подтверждает только проверенные значения, не идентичность исторических единиц. Не запускать исправления или округление.

```sql
with catalog_rows(source, id, project_item_id, quantity, zero_allowed) as (
    select 'Комплектация', a.id, a.project_item_id, a.quantity, false
    from project_item_allocations a
    union all
    select 'Закупка', p.id, p.project_item_id, p.requested_quantity, false
    from procurement_lines p
    union all
    select 'Покрытие RFQ', p.id, p.project_item_id, p.rfq_covered, true
    from procurement_lines p
    union all
    select 'Счёт', i.id, p.project_item_id, i.quantity, false
    from supplier_invoice_lines i
    join procurement_lines p on p.id = i.procurement_line_id
    union all
    select 'Приход', d.id, p.project_item_id, d.quantity, false
    from supplier_delivery_lines d
    join procurement_lines p on p.id = d.procurement_line_id
    union all
    select 'Накладная', t.id, t.project_item_id, t.quantity, false
    from material_transfer_items t
    union all
    select 'Накладная: распределение', a.id, t.project_item_id, a.quantity, false
    from material_transfer_invoice_allocations a
    join material_transfer_items t on t.id = a.material_transfer_item_id
    union all
    select 'Акт', t.id, a.project_item_id, t.quantity, false
    from transfer_act_items t
    join project_item_allocations a on a.id = t.project_item_allocation_id
), samples(source, id, unit, quantity, allowed_step, zero_allowed) as (
    select r.source, r.id, u.name, r.quantity, u.quantity_step, r.zero_allowed
    from catalog_rows r
    join project_items pi on pi.id = r.project_item_id
    join catalog_items ci on ci.id = pi.catalog_item_id
    join measurement_units u on u.id = ci.measurement_unit_id
    union all
    select 'Запрос: снимок', l.id, l.unit, l.quantity, u.quantity_step, false
    from supplier_request_lines l
    left join measurement_units u on u.id = l.measurement_unit_id
    union all
    select 'Запрос: начало покрытия', l.id, l.unit, l.coverage_start, u.quantity_step, true
    from supplier_request_lines l
    left join measurement_units u on u.id = l.measurement_unit_id
    union all
    select 'Удалённый приход', d.line_id, u.name, d.quantity, u.quantity_step, false
    from receipt_deletions d
    left join measurement_units u on u.id = d.measurement_unit_id
)
select source, id, unit, quantity, allowed_step,
       case when allowed_step is null then 'UNIT_UNKNOWN' else 'STEP_OR_SIGN' end as finding
from samples
where allowed_step is null
   or quantity < 0 or (quantity = 0 and not zero_allowed)
   or mod(quantity, allowed_step) <> 0
order by source, id;
```

Запрос не выполняет исправлений. Если найдены строки, сначала сверить
исходный документ и единицу измерения; не округлять историю.
