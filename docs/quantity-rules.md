# Количества изделий

Единица берётся из каталога, не из отправленной формы. Общее правило
`MeasurementUnit.stepFor` устанавливает шаг 1 для «шт.» / «шт», 0,1 для «м» и «кг».
Для прочих единиц сохранено действующее правило 0,0001. Дробные нули не меняют
значения: 10,0000 шт. и 2,5000 м допустимы; 0,5 шт. и 2,55 м недопустимы.
Точность хранения в БД не определяет шаг ввода.

При выборе изделия автопоиск передаёт серверное значение шага во все строки
распределения; новые строки наследуют тот же шаг. Смена единицы не округляет введённые
значения. Для аналога используется его собственная единица. Для запросов, закупок,
счетов, приходов, актов и накладных шаг также получается от исходной позиции.
Нулевое количество разрешено только там, где оно означает пропуск строки/остатка;
при сохранении проверяются кратность, доступные остатки и доменные ограничения.

## Проверка истории без изменения данных (PostgreSQL)

Выполнить при необходимости в режиме только чтения. Запрос возвращает **только**
подозрительные количества и их исходные строки; пустой результат означает, что
проверенные значения соответствуют шагу. Для каталожных документов используется
**нынешняя** единица исходной позиции. Если её переименовывали или меняли, результат
не доказывает ошибку в документе на дату его создания. У запросов поставщикам,
наоборот, проверяется единица из сохранённого снимка строки. Подтверждённые письма
и файлы не пересчитываются. Строки актов по лазерной резке не являются каталожными
и не входят в этот запрос (при вводе лазерной резки действует правило целых штук).

```sql
with catalog_rows(source, id, project_item_id, quantity) as (
    select 'Комплектация', a.id, a.project_item_id, a.quantity
    from project_item_allocations a
    union all
    select 'Закупка', p.id, p.project_item_id, p.requested_quantity
    from procurement_lines p
    union all
    select 'Счёт', i.id, p.project_item_id, i.quantity
    from supplier_invoice_lines i
    join procurement_lines p on p.id = i.procurement_line_id
    union all
    select 'Приход', d.id, p.project_item_id, d.quantity
    from supplier_delivery_lines d
    join procurement_lines p on p.id = d.procurement_line_id
    union all
    select 'Накладная', t.id, t.project_item_id, t.quantity
    from material_transfer_items t
    union all
    select 'Накладная: распределение', a.id, t.project_item_id, a.quantity
    from material_transfer_invoice_allocations a
    join material_transfer_items t on t.id = a.material_transfer_item_id
    union all
    select 'Акт', t.id, a.project_item_id, t.quantity
    from transfer_act_items t
    join project_item_allocations a on a.id = t.project_item_allocation_id
), samples(source, id, unit, quantity) as (
    select r.source, r.id, u.name, r.quantity
    from catalog_rows r
    join project_items pi on pi.id = r.project_item_id
    join catalog_items ci on ci.id = pi.catalog_item_id
    join measurement_units u on u.id = ci.measurement_unit_id
    union all
    select 'Запрос: снимок', l.id, l.unit, l.quantity
    from supplier_request_lines l
), checked as (
    select s.*, case lower(trim(s.unit))
        when 'шт' then 1 when 'шт.' then 1
        when 'м' then 0.1 when 'кг' then 0.1 else 0.0001
    end as allowed_step
    from samples s
)
select source, id, unit, quantity, allowed_step
from checked
where quantity <= 0 or mod(quantity, allowed_step) <> 0
order by source, id;
```

Запрос не выполняет исправлений. Если найдены строки, сначала сверить
исходный документ и единицу измерения; не округлять историю.
