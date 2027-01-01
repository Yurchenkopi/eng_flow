# Модель предметной области EngFlow

Справочник основных сущностей и бизнес-инвариантов. Полная физическая схема определяется действующими Liquibase changelog и кодом (на дату ревизии 001–052). Нерешённые вопросы отмечены `TODO / Open Question`; планируемые сущности не считаются реализованными.

## 1. ER-диаграмма

```mermaid
erDiagram
    APP_USER ||--o{ APP_USER_ROLE : has
    APP_USER ||--o{ PROJECT_RESPONSIBLE_ENGINEER : assigned
    PROJECT ||--o{ PROJECT_RESPONSIBLE_ENGINEER : managed_by
    APP_USER o|--o{ SUPPLIER_DELIVERY : registered_by
    ORGANIZATION ||--o{ CONTACT : has
    ORGANIZATION o|--o{ PROJECT : legacy_customer
    ORGANIZATION ||--o{ CONTRACT : customer
    CONTRACT ||--|{ CONTRACT_LINE : includes
    PROJECT ||--o{ CONTRACT_LINE : specified_by
    PROJECT o|--o{ PROJECT : based_on
    CONTRACT_LINE o|--o{ PROCUREMENT : supplies
    CONTRACT_LINE ||--o{ TRANSFER_ACT : scopes
    CONTRACT_LINE ||--o{ MATERIAL_TRANSFER : scopes
    CONTRACT_LINE ||--o{ LASER_CUTTING_ORDER : scopes
    PROJECT ||--o{ PROJECT_IMAGE : has
    PROJECT ||--o{ PROJECT_ASSEMBLY : contains
    PROJECT ||--o{ PROJECT_ITEM : requires
    PROJECT_ITEM ||--|{ PROJECT_ITEM_ALLOCATION : distributed_as
    PROJECT_ASSEMBLY o|--o{ PROJECT_ITEM_ALLOCATION : groups
    CATALOG_ITEM ||--o{ PROJECT_ITEM : requested_as
    CATALOG_ITEM ||--o{ ITEM_SUPPLIER : offered_by
    CATALOG_ITEM ||--o{ CATALOG_ITEM_ANALOG : first_item
    CATALOG_ITEM ||--o{ CATALOG_ITEM_ANALOG : second_item
    ORGANIZATION ||--o{ ITEM_SUPPLIER : supplier
    PROJECT ||--o{ PROCUREMENT : has
    ORGANIZATION ||--o{ PROCUREMENT : supplier
    PROCUREMENT ||--o{ PROCUREMENT_LINE : contains
    PROJECT_ITEM ||--o{ PROCUREMENT_LINE : requested_as
    ORGANIZATION ||--o{ SUPPLIER_INVOICE : issues
    SUPPLIER_INVOICE ||--o{ SUPPLIER_INVOICE_LINE : contains
    PROCUREMENT_LINE ||--o{ SUPPLIER_INVOICE_LINE : distributed_as
    PROJECT ||--o{ TRANSFER_ACT : documented_by
    TRANSFER_ACT ||--|{ TRANSFER_ACT_ITEM : contains
    PROJECT_ITEM_ALLOCATION ||--o{ TRANSFER_ACT_ITEM : transferred_as
```

Диаграмма показывает основные связи, включая пользователей и назначения. Файловое хранилище не является отдельной бизнес-сущностью; склад, официальные регистрационные письма и учёт времени остаются будущими областями; реализованная исходящая почта описана ниже.

## 2. Project

**Назначение:** инженерное описание типа установки по КД. Проект существует независимо от договоров. Количество установок для планирования задаётся в ContractLine.

Поля: `id`, `designation` (обязательное, уникальное), `name`, `modificationName`, `customer -> Organization`, `status`, `completionDate` (nullable), `description`, `basedOnProject -> Project` (nullable), `createdAt`, `updatedAt`.

Статусы: `DESIGN`, `PRODUCTION`, `COMPLETED`.

Связи:

- `Organization 1:N Project`: прежняя необязательная связь с заказчиком проекта. Заказчики по договорам определяются независимо.
- Самоссылка `Project 1:N Project`: исходный проект может быть основой нескольких новых; у нового проекта не более одного `basedOnProject`.
- `Project 1:N ProjectImage`, `ProjectAssembly`, `ProjectItem`, `Procurement`, `TransferAct`.

Правила:

- Используется `modificationName`, не `modelName`.
- `completionDate` — фактическая дата завершения; до завершения равна `NULL`. Отдельное `plannedCompletionDate` пока не вводится.
- Год выводится из `completionDate` и отдельно не хранится.
- `designation` обязательно и уникально; жесткая валидация формата пока отсутствует.
- `basedOnProject` означает происхождение и возможное копирование; проекты не синхронизируются после создания. Закупки, счета, приходы и `completionDate` динамически не наследуются.

`TODO / Open Question`: нормализация обозначения и точный состав копируемых данных.

## 3. ProjectImage

**Назначение:** метаданные фотографии проекта.

Поля: `id`, `project -> Project`, `originalFileName`, `storageName`, `description`, `isPrimary`, `sortOrder`.

Связь: `Project 1:N ProjectImage`; фотография принадлежит одному проекту.

Правила: изображение не хранится в PostgreSQL как BLOB; `storageName` является идентификатором/путем отдельного переносимого файлового хранилища, не абсолютным пользовательским Windows-путем.

`TODO / Open Question`: единственность основной фотографии, форматы, размеры, удаление файлов и точная семантика `storageName`.

## 4. Organization

**Назначение:** единая организация-заказчик и/или поставщик.

Поля: `id`, `name`, `shortName`, `inn`, `kpp`, `ogrn`, `legalAddress`, `postalAddress`, `website`, `notes`, `createdAt`, `updatedAt`; роли `CUSTOMER`, `SUPPLIER`, `MANUFACTURER`.

Связи: `Organization 1:N Contact`, `Project` (как заказчик), `ItemSupplier` и `Procurement` (как поставщик).

Правила: организация хранит набор ролей и может одновременно иметь `CUSTOMER` и `SUPPLIER`; значение `BOTH` не используется; отдельные `Customer` и `Supplier` не создаются.

`TODO / Open Question`: обязательность и уникальность реквизитов, поддержка иностранных организаций.

## 5. Contact

**Назначение:** контакт организации для коммуникаций, запросов и универсальных писем.

Поля: `id`, `organization -> Organization`, `fullName`, `position`, `email`, `phone`, `isPrimary`, `notes`.

Связь: `Organization 1:N Contact`; контакт принадлежит одной организации.

`TODO / Open Question`: единственность основного контакта, обязательность и валидация email/телефона.

## 6. CatalogItem

**Назначение:** позиция общего каталога ранее использованных покупных изделий.

Поля: `id`, `designation`, `name`, `manufacturerOrganization -> Organization` (nullable), `manufacturer` (исходный текст), `measurementUnit -> MeasurementUnit`, `notes`, `createdAt`, `updatedAt`.

Связи: `CatalogItem 1:N ItemSupplier`, `CatalogItem 1:N ProjectItem`; через `ItemSupplier` реализуется `CatalogItem N:M Organization`.

Правила: стандартные и прочие изделия находятся в одном каталоге; стандарт может быть частью обозначения/наименования; `designation` пока не уникально; единица обязательна и выбирается из справочника.

`TODO / Open Question`: определение дубликатов при неуникальном обозначении.

### 6.1. MeasurementUnit

**Назначение:** небольшой справочник допустимых единиц измерения.

Поля: `id`, `name` (уникальное обязательное обозначение), `fullName`, `quantityStep` (DECIMAL(19,4)), `active`, `createdAt`, `updatedAt`.

Связь: `MeasurementUnit 1:N CatalogItem`.

Управление администратором, проверка кратности и исторических зависимостей; неактивная единица сохраняется в истории. При миграции 048: шт./шт = 1, м/кг = 0,1, остальные = 0,0001, добавлена уп. Новые значения задаются явно. См. [measurement-units.md](measurement-units.md).

## 7. ItemSupplier

**Назначение:** возможность приобретения изделия у конкретного поставщика.

Поля: `id`, `catalogItem -> CatalogItem`, `supplier -> Organization`, `supplierArticle` (nullable), `notes` (nullable), `createdAt`, `updatedAt`.

Связи: `CatalogItem 1:N ItemSupplier`; `Organization 1:N ItemSupplier`; вместе — связь `CatalogItem N:M Organization` с атрибутами. Пара `catalogItem + supplier` уникальна; `supplier` обязан иметь роль `SUPPLIER`.

### 7.1. CatalogItemAnalog

**Назначение:** хранит симметричную связь между двумя взаимозаменяемыми позициями каталога.

Поля: `id`, `firstCatalogItem -> CatalogItem`, `secondCatalogItem -> CatalogItem`, `createdAt`.

Правила: пара хранится в каноническом порядке id, поэтому `A-B` и `B-A` являются одной связью; связь с самим собой и повтор пары запрещены. Удаление связи не удаляет изделия. При замене позиции проекта количества перераспределяются отдельно для каждой исходной allocation с сохранением section, subsection, `appliesFor` и notes; идентичная allocation существующей позиции-аналога увеличивается, а второй `ProjectItem` не создается.

Правила: организация выступает поставщиком; будущая рекомендация может опираться на исторически приобретенное количество и не ограничивает ручной выбор.

Пара `catalogItem + supplier` уникальна в действующей схеме.

Типичный срок, URL, цены и прочие будущие сведения сейчас не добавляются.

`TODO / Open Question`: подтвердить tentative-ограничение пары изделие–поставщик с учетом возможных нескольких вариантов/артикулов одного поставщика.

## 8. ProjectAssembly

**Назначение:** условное верхнеуровневое функциональное разбиение установки для классификации комплектации, не полная структура КД. В UI используется термин «Раздел».

Поля: `id`, `project -> Project`, `name`, `designation` (nullable), `notes`.

Связи: `Project 1:N ProjectAssembly`; `ProjectAssembly 1:N ProjectSubsection`; необязательная связь с `ProjectItemAllocation`.

Копирование в производный проект не создаёт динамического наследования.

Примеры разделов: вакуумная система, газовая система, рама, система охлаждения, пневматика, электрическая часть. Назначение раздела для `ProjectItem` необязательно.

Внутри проекта очевидные дубли имени узла без учета регистра не допускаются; сложная нормализация названий не выполняется.

`TODO / Open Question`: нужна ли жесткая уникальность имени на уровне БД, сортировка узлов и состав копируемых данных.

### 8.1. ProjectSubsection

**Назначение:** необязательная детализация раздела для указания сборки/узла.

Поля: `id`, `projectAssembly -> ProjectAssembly`, `designation`, `createdAt`, `updatedAt`.

Связи: `ProjectAssembly 1:N ProjectSubsection`; `ProjectSubsection 1:N ProjectItemAllocation`.

Правила: designation обязателен; подраздел принадлежит ровно одному разделу; полная структура КД и сущность детали не моделируются. `appliesFor` не является свойством подраздела.

## 9. ProjectItem

**Назначение:** потребность конкретного проекта в покупном изделии, не заказ.

Поля: `id`, `project -> Project`, `catalogItem -> CatalogItem`, `notes`, `createdAt`, `updatedAt`. `requiredQuantity` — вычисляемая сумма allocations, не отдельная колонка.

Связи: `Project 1:N ProjectItem`; `CatalogItem 1:N ProjectItem`; `ProjectItem 1:N ProjectItemAllocation`; `ProjectItem 1:N ProcurementLine`.

Правила:

- поставщик не является обязательным свойством;
- потребность делится между несколькими заказами/поставщиками;
- в одном проекте пара `project + catalogItem` уникальна;
- `requiredQuantity` вычисляется как сумма дробных quantities allocations;
- отдельного поля единицы нет; `requiredQuantity` использует единицу связанного `CatalogItem`.
- `requiredQuantity` — норма на одну установку. Множитель для производства берётся из ContractLine.
- В UI список потребностей называется «Комплектация»; порядковый номер строки вычисляется при отображении и не является полем модели.
- Поиск/autocomplete каталога и создание новой позиции на основе существующей являются UI-операциями и не меняют связи модели.

`TODO / Open Question`: изменение потребности после заказа, учет собственного наличия.

### 9.1. ProjectItemAllocation

**Назначение:** распределяет количество агрегированной позиции комплектации по разделу проекта.

Поля: `id`, `projectItem -> ProjectItem`, `projectAssembly -> ProjectAssembly` (nullable), `projectSubsection -> ProjectSubsection` (nullable), `appliesFor` (nullable), `quantity`, `notes`, `createdAt`, `updatedAt`.

Связи: `ProjectItem 1:N ProjectItemAllocation`; необязательная `ProjectAssembly 1:N ProjectItemAllocation`; `ProjectItemAllocation 1:N TransferActItem`.

Правила: quantity — положительный `BigDecimal` с шагом единицы `CatalogItem`; отсутствие раздела означает «Без раздела»; общая потребность родителя равна сумме allocations. Подраздел необязателен и при наличии обязан принадлежать выбранному разделу. `appliesFor` — свободный текст и не обязан соответствовать подразделу. Без подраздела для одного section разрешена одна строка. При наличии подраздела уникальна комбинация `section + subsection + appliesFor`; один subsection может иметь несколько строк с разным `appliesFor`.

## 10. Procurement

**Назначение:** закупочный процесс у конкретного поставщика в рамках одного проекта.

Поля: `id`, `project -> Project`, `supplier -> Organization`, `sequenceNumber`, `rfqSentAt` (nullable), `deletedAt` (nullable), `notes` (nullable), `createdAt`, `updatedAt`.

Связи: `Project 1:N Procurement`; `Organization 1:N Procurement`; `Procurement 1:N ProcurementLine`; связь со счетами является производной через `ProcurementLine -> SupplierInvoiceLine`.

Правила: supplier обязан иметь роль `SUPPLIER`; один поставщик может иметь несколько Procurement одного проекта; `rfqSentAt` используется вместе с рабочим покрытием и событиями запроса, не определяет количество сам по себе. Ручная отметка и SMTP-отправка остаются независимыми способами регистрации; отмена снимает действующее покрытие без удаления истории. Редактирование свободных строк не требует отмены запроса; связанные счета/приходы и количественные пределы обязательны. `sequenceNumber` уникален для `project + supplier`; отображаемый номер формируется как `<нормализованное имя поставщика>_<sequence>_<date>` и не является первичным ключом. При удалении Procurement удаляются относящиеся к ней SupplierInvoiceLine, но общий SupplierInvoice и его файл сохраняются; `deletedAt` сохраняет занятый номер. Активные выборки исключают tombstone-записи.

`TODO / Open Question`: ручная корректировка даты отправки RFQ и полный жизненный цикл закупки.

## 11. ProcurementLine

**Назначение:** количество конкретной проектной потребности, запрошенное у поставщика в рамках Procurement.

Поля: `id`, `procurement -> Procurement`, `projectItem -> ProjectItem`, `requestedQuantity`, `notes` (nullable), `createdAt`, `updatedAt`.

Связи: `Procurement 1:N ProcurementLine`; `ProjectItem 1:N ProcurementLine`; `ProcurementLine 1:N SupplierInvoiceLine`.

Правила: ProjectItem принадлежит проекту Procurement; количество положительное и дробное; пара `procurement + projectItem` уникальна; одна потребность может находиться в Procurement нескольких поставщиков; суммарно запрошенное количество по всем поставщикам одной позиции договора ограничено её расчётной потребностью.

## 12. SupplierInvoice

**Назначение:** самостоятельный счет конкретного поставщика, способный объединять позиции нескольких закупок и проектов этого поставщика; сам факт его получения еще не означает размещенный заказ.

Поля: `id`, `supplier -> Organization`, `invoiceNumber`, `invoiceDate`, `currencyCode`, `paymentSubmittedDate` (nullable), `fileOriginalName` (nullable), `fileStorageName` (nullable), `fileContentType` (nullable), `notes` (nullable), `createdAt`, `updatedAt`.

Связи: `Organization 1:N SupplierInvoice`; `SupplierInvoice 1:N SupplierInvoiceLine`; производная N:M между SupplierInvoice и Procurement реализована только через SupplierInvoiceLine и ProcurementLine.

Правила: supplier обязателен, имеет роль `SUPPLIER` и должен совпадать с поставщиком каждой закупки в строках счета. `currencyCode` — обязательный трехбуквенный ISO-код валюты счета; значение по умолчанию — `RUB`. UI предлагает как минимум `RUB`, `USD`, `EUR`, `CNY`, но модель допускает и другие ISO-валюты. Валюта принадлежит счету, поэтому все его строки используют одно значение. Изменение валюты не пересчитывает `unitPrice`. Действие «Передать в оплату» устанавливает `paymentSubmittedDate`; это дата передачи в бухгалтерию / на оплату, а не фактическая оплата, и только после нее количества строк счета считаются заказанными. Фактическая оплата фиксируется отдельно. Файл хранится через общий `FileStorageService`, а БД содержит пользовательское имя, content type и относительный storage key. Корень задается `ENGFLOW_STORAGE_ROOT`; production target — Linux/Orange Pi, каталог может отдельно публиковаться через Samba. Новые файлы счетов группируются по году и поставщику; физическое имя защищено от коллизий. Отсутствующий файл не удаляет метаданные автоматически и отображается как недоступный. Та же файловая абстракция предназначена для будущих документов.

`exchangeRate` (nullable DECIMAL(20,8)) и `exchangeRateDate` (nullable DATE) образуют пару; для RUB курс 1 не хранится. Отмена передачи неоплаченного счёта и её аудит реализованы. TODO / Open Question: исправительные документы, НДС и автоматические курсы.

## 13. SupplierInvoiceLine и производные показатели

**Назначение:** распределяет часть `ProcurementLine` в конкретный счет.

Поля: `id`, `supplierInvoice -> SupplierInvoice`, `procurementLine -> ProcurementLine`, `quantity`, `unitPrice` (nullable), `notes` (nullable), `deliveryTermType` (nullable: `WORKING_DAYS`, `CALENDAR_DAYS`, `FIXED_DATE`), `deliveryTermDays` (nullable), `plannedDeliveryDate` (nullable).

Связи: `SupplierInvoice 1:N SupplierInvoiceLine`; `ProcurementLine 1:N SupplierInvoiceLine`.

Правила: поставщик ProcurementLine совпадает с `SupplierInvoice.supplier`; разные строки одного счета могут принадлежать разным Procurement и Project одного поставщика. Количество положительное и дробное; пара `supplierInvoice + procurementLine` уникальна; сумма количества по всем счетам строки не превышает `requestedQuantity`.

Для `WORKING_DAYS` и `CALENDAR_DAYS` требуется положительное `deliveryTermDays`, а `plannedDeliveryDate` рассчитывается от `paidDate` или предварительно от `paymentSubmittedDate`; при отсутствии базовой даты исходный срок сохраняется, расчетная дата равна `NULL`. Рабочие дни — Monday-Friday. Для `FIXED_DATE` пользователь задает дату, а количество дней равно `NULL`; эта дата не пересчитывается.

Стоимость строки вычисляется как `quantity * unitPrice`. Итог счета складывает строки с указанной ценой в валюте счета; строки с `unitPrice = NULL` не считаются нулевыми, а помечают итог как неполный. Итоги закупки и проекта сохраняют суммы по `currencyCode`; рублёвый итог использует сохранённый курс конкретного счёта, а не текущий рыночный. Отсутствие курса помечает рублёвый итог неполным. [Правила расчёта стоимости](cost-analysis.md). Стоимость проекта рассчитывается только по строкам счетов текущего проекта; `paymentSubmittedDate` и приход не изменяют стоимость. Плановая дата комплектации учитывает открытые строки счетов. При просрочке показывается самый ранний пропущенный срок, иначе последний ожидаемый.

Производные показатели `ProjectItem`:

- `requestedQuantity` в расчётном представлении — действующее покрытие RFQ: сумма `procurement_lines.rfq_covered` по действующим закупкам контекста либо покрытие самостоятельного мониторинга, выбирается максимум. Не равно полному объёму закупки только по наличию `rfqSentAt`;
- `plannedQuantity` — сумма всех `ProcurementLine.requestedQuantity` независимо от `rfqSentAt`;
- `orderedQuantity` — сумма `SupplierInvoiceLine.quantity` по всем поставщикам и счетам только при `paymentSubmittedDate != NULL`;
- при нулевом planned статус `NOT_PLANNED`; при наличии неотправленных строк — `PLANNED`; частичное и полное покрытие отправленного запроса дают `PARTIALLY_REQUESTED` и `REQUESTED`;
- положительное ordered имеет приоритет и дает `PARTIALLY_ORDERED` либо `ORDERED` относительно requiredQuantity;
- `PARTIALLY_RECEIVED` и `RECEIVED` рассчитываются по зарегистрированным приходам; `IN_STOCK` остается будущим складским состоянием.

`SupplierDelivery` относится к одной закупке. Каждая `SupplierDeliveryLine` имеет обязательные связи с `SupplierInvoiceLine` и её `ProcurementLine`. Составной внешний ключ исключает разные источники. Один приход может содержать несколько строк, одна строка счёта допускает несколько приходов.

Сумма строк прихода по `ProjectItem` определяет фактически полученное количество. Статусы обеспечения имеют приоритет: получено, затем заказано, затем запрошено, затем запланировано.

`TODO / Open Question`: склад, возвраты, перепоставка, изменение потребности и отмена/изменение заказа. Автор регистрации и последний редактор прихода фиксируются на сервере; подробнее в разделе пользователей ниже.

## 14. TransferAct

**Назначение:** документирует передачу выбранных позиций комплектации одного проекта в цех.

Поля: `id`, `number`, `year`, `actDate`, `project -> Project`, `deliveredBy`, `receivedBy`, `notes`, `transferred`, `createdAt`.

Связи: `Project 1:N TransferAct`; `TransferAct 1:N TransferActItem`.

Правила: пользователь не вводит номер; сервис назначает его последовательно в пределах года и отображает как `N/YYYY`; пара `year + number` уникальна. Для выдачи номера используется отдельный технический годовой счетчик с транзакционной блокировкой, а не `max(number) + 1`. Новый акт имеет состояние черновика (`transferred = false`) и может быть отредактирован или удален. После подтверждения (`transferred = true`) акт и строки нельзя редактировать до подтвержденного возврата в черновик. Разрешено удалить целиком акт любого статуса вместе с TransferActItem; вычисляемые количества передачи после удаления пересчитываются из БД. Пустой черновик допустим, но подтвердить его нельзя. Доступны HTML, DOCX и PDF.

`TODO / Open Question`: отдельный исправительный документ вместо реализованного возврата в черновик; пропуски номеров после отката/аннулирования; стратегия первичного создания годового счетчика при нескольких экземплярах приложения; дальнейшее расширение производственных источников помимо комплектации и лазерной резки.

## 15. TransferActItem

**Назначение:** количество конкретной проектной потребности, переданное по акту в указанную конечную сборку/место применения.

Поля: `id`, `transferAct -> TransferAct`, `projectItemAllocation -> ProjectItemAllocation`, `destinationDesignation`, `appliesFor`, `shopNumber`, `quantity`, `notes`.

Связи: `TransferAct 1:N TransferActItem`; `ProjectItemAllocation 1:N TransferActItem`. Allocations одного CatalogItem могут встречаться в акте несколькими строками.

Правила:

- `quantity` — положительное дробное число (`BigDecimal`);
- выбрать для акта можно только allocation с подразделом;
- `destinationDesignation` и `appliesFor` — независимые исторические snapshot-значения, заполняемые соответственно из подраздела и allocation при создании строки;
- обозначение и наименование изделия не дублируются и читаются по цепочке `TransferActItem -> ProjectItemAllocation -> ProjectItem -> CatalogItem`;
- `transferredQuantity` для `ProjectItem` вычисляется как сумма `quantity` связанных `TransferActItem` только из подтвержденных актов и отдельно не хранится; черновики на расчет не влияют;
- передача сверх `ProjectItem.requiredQuantity` в первой версии запрещена валидацией;
- `totalSameCatalogItem` вычисляется для отображения как сумма количества того же `CatalogItem` внутри текущего акта и не хранится.

`TODO / Open Question`: допустимые сценарии осознанной сверхпередачи; влияние аннулированных актов после появления расширенного жизненного цикла документов.

## 16. Производные показатели передачи

- Передано по потребности: сумма `TransferActItem.quantity` для конкретного `ProjectItem` в подтвержденных актах.
- Остаток к передаче в договорном контексте: норма × ContractLine.quantity минус подтверждённая передача в этом контексте, с проверкой полученного количества для закупаемых изделий; распределения и источники учитываются отдельно.
- «Всего» в строке акта: сумма `TransferActItem.quantity` по одинаковому `CatalogItem` в пределах одного `TransferAct`.

## 17. Намеренно не зафиксированные сущности

Поля и связи следующих областей пока не согласованы, поэтому они не включены в ER-диаграмму:

- склад и распределение собственного наличия (возможное направление `WarehouseAllocation`);
- отдельный складской учет приемки и распределения (существующие приходы представлены `SupplierDelivery`);
- официальные письма (`OfficialLetter`);
- учет времени (возможное направление `WorkLog`, только после анализа `hours_meter`).

Названия в скобках — рабочие ориентиры из требований, а не утвержденные сущности.

## 18. MaterialTransfer

`MaterialTransfer` принадлежит ровно одному `Project`, ссылается на обязательную `recipientOrganization`, содержит дату,
примечание, timestamps и метаданные сохраненного XLSX snapshot. Это подготовка данных для бухгалтерии, не официальный М-15.

`MaterialTransferItem` принадлежит документу и одному `ProjectItem`, хранит `quantity` и примечание. Его дочерние
`MaterialTransferInvoiceAllocation` связывают часть количества с конкретной `SupplierInvoiceLine`. Сумма allocations не
превышает количество item; разница вычисляется как «Счет не указан». Allocation положителен и не может превышать остаток
строки счета после allocations других документов. При редактировании собственные allocations документа исключаются из
уже использованного количества.

Связи: `Project 1:N MaterialTransfer`, `Organization 1:N MaterialTransfer`, `MaterialTransfer 1:N MaterialTransferItem`,
`ProjectItem 1:N MaterialTransferItem`, `MaterialTransferItem 1:N MaterialTransferInvoiceAllocation`,
`SupplierInvoiceLine 1:N MaterialTransferInvoiceAllocation`.

## 19. LaserCutting

`LaserCuttingOrder`: `id`, `project`, `manufacturerOrganization`, `status`, `notes`, `createdAt`, `updatedAt`.
`LaserCuttingItem`: `id`, `laserCuttingOrder`, `designation`, `name`, `quantity`. Количество хранится как число, для самостоятельной лазерной резки действуют правила целого количества.
Строка лазерной резки намеренно не связана с каталогом покупных изделий.

Связи: `Project 1:N LaserCuttingOrder`, `Organization 1:N LaserCuttingOrder`,
`LaserCuttingOrder 1:N LaserCuttingItem`.

## 20. Расширение TransferAct

`TransferAct.manufacturerOrganization` — nullable FK для совместимости со старыми данными; в UI нового документа выбор
обязателен. `TransferActItem` имеет два nullable source FK: `projectItemAllocation` и `laserCuttingItem`. Ограничение БД и
сервисная валидация требуют XOR — заполнен ровно один источник. Для лазерного источника переданным считается количество
только из актов с `transferred = true`; при редактировании текущий акт не уменьшает собственный допустимый максимум.

```mermaid
erDiagram
    PROJECT ||--o{ MATERIAL_TRANSFER : contains
    ORGANIZATION ||--o{ MATERIAL_TRANSFER : recipient
    MATERIAL_TRANSFER ||--|{ MATERIAL_TRANSFER_ITEM : has
    PROJECT_ITEM ||--o{ MATERIAL_TRANSFER_ITEM : source
    MATERIAL_TRANSFER_ITEM ||--o{ MATERIAL_TRANSFER_INVOICE_ALLOCATION : allocates
    SUPPLIER_INVOICE_LINE ||--o{ MATERIAL_TRANSFER_INVOICE_ALLOCATION : source
    PROJECT ||--o{ LASER_CUTTING_ORDER : contains
    ORGANIZATION ||--o{ LASER_CUTTING_ORDER : manufacturer
    LASER_CUTTING_ORDER ||--|{ LASER_CUTTING_ITEM : has
    ORGANIZATION o|--o{ TRANSFER_ACT : manufacturer
    LASER_CUTTING_ITEM ||--o{ TRANSFER_ACT_ITEM : source
```

`TODO / Open Question`: правила исправления уже сформированного XLSX snapshot и жизненный цикл/аннулирование
`MaterialTransfer`; будущие CAD-файлы лазерной резки и автоматизация КОМПАС-3D.

### Вычисления рабочего стола

Фактически получено по строке счёта столько, сколько указано в сумме её строк приходов. Остаток равен количеству по строке минус эта сумма. При редактировании сумма исключает сам изменяемый приход.

Просрочена открытая строка оплаченного счёта со сроком раньше сегодняшней даты. Для строки закупки суммируются только просроченные остатки. Дни считаются от самого раннего истёкшего открытого срока.

Для передачи в цех учитываются распределения с подразделом. Из полученного количества (в пределах потребности) вычитаются вся потребность без подраздела и количество по подтверждённым актам комплектации. Положительный остаток гарантирован для цеха в целом. При частичном приходе рабочий стол не приписывает его конкретному подразделу. Черновики и строки лазерной резки не считаются фактом передачи изделий комплектации. Показатели вычисляются при чтении.

### Производитель и сохранение каталога

CatalogItem.manufacturerOrganization использует FK manufacturer_id с запретом удаления используемой организации. MANUFACTURER добавлена к OrganizationRole и может сочетаться с CUSTOMER и SUPPLIER. Отображается shortName, при его отсутствии name; для неразрешённых данных используется прежняя строка manufacturer. Поиск учитывает оба имени организации и исходный текст. Каталог и комплектация загружают производителя вместе с изделием, количество использующих проектов вычисляется групповым запросом.

CatalogItemForm хранит локальные значения формы и списки связей. CatalogItemFormService сохраняет организацию производителя, изделие, поставщиков и симметричные аналоги в одной транзакции. Копия изделия сохраняет прежние правила переноса связей. Миграция 027 выполняет нормализацию пробелов и регистра в Java одинаково для PostgreSQL и H2, не объединяет приблизительные совпадения и сохраняет исходный manufacturer для ручного разрешения неоднозначностей. Для выбора производителя требуется роль MANUFACTURER; добавить эту роль существующей организации при сохранении изделия может только ADMIN.

### Архивирование, удаление и объединение справочников

Миграция 028 добавляет CatalogItem.archivedAt и Organization.archivedAt без изменения существующих связей. DirectoryLifecycleService выполняет предварительные групповые проверки и транзакционные операции. DirectoryLifecycleController предоставляет подтверждение массовых и одиночных действий. Записи блокируются перед изменением; внешние ключи и уникальные ограничения остаются дополнительной защитой.

Учитываемые зависимости изделий:
- ProjectItem → CatalogItem, включая завершённые проекты.
- ProcurementLine → ProjectItem.
- SupplierDeliveryLine → SupplierInvoiceLine → ProcurementLine. Прямая связь SupplierDeliveryLine → ProcurementLine согласована с этой цепочкой.
- TransferActItem → ProjectItemAllocation → ProjectItem.
- MaterialTransferItem → ProjectItem.
- MaterialTransferInvoiceAllocation → SupplierInvoiceLine / MaterialTransferItem.
- ItemSupplier и обе стороны CatalogItemAnalog — справочные связи.

Учитываемые зависимости организаций:
- CatalogItem.manufacturerOrganization.
- Project.customer.
- Procurement.supplier, включая tombstone-записи.
- SupplierInvoice.supplier, включая межпроектные счета.
- TransferAct.manufacturerOrganization.
- MaterialTransfer.recipientOrganization.
- LaserCuttingOrder.manufacturerOrganization.
- Contact.organization, ItemSupplier.supplier и Organization.roles.

Для изделия физическое удаление разрешено только без операционных зависимостей; справочные связи удаляются отдельно. Для организации контакты и ItemSupplier не блокируют удаление, остальные перечисленные назначения блокируют. При объединении организаций все ссылки перенаправляются на основную запись, роли объединяются. Файловые ключи не изменяются. Полностью одинаковые контакты удаляются как повторы, остальные сохраняются.

Объединение каталога вызывает ProjectItemService.moveCatalogReferences и существующий алгоритм merge распределений, актов, закупок и накладных. Аналоги приводятся к канонической паре ID, повторы и самоссылки исключаются. Разные непустые артикулы блокируют операцию; примечания сохраняются вместе. Свойства основной записи меняются только по выбранным источникам.

Конфликты ручного разрешения: разные единицы измерения; несколько объединяемых изделий в одной закупке; разные артикулы у одной пары изделие–поставщик; совпадающие sequenceNumber в одном проекте после объединения поставщиков (включая удалённые номера); одинаковые invoiceNumber объединяемых организаций. Счета и закупки остаются самостоятельными документами. Архивное состояние основной записи сохраняется.

## Пользователи, назначения и авторство

`AppUser` хранится в `app_users`: id, уникальное нормализованное username (латиница, цифры, точка, дефис,
подчеркивание, 3–100 символов), passwordHash (BCrypt), fullName, необязательный email, enabled,
createdAt, updatedAt, lastLoginAt и securityVersion. Последняя версия используется только для прекращения
действия ранее открытых сессий. Пароли в исходном виде не сохраняются и не возвращаются в UI/JSON.

`UserRole` содержит ADMIN, LEAD_ENGINEER, ACCOUNTANT, USER; набор хранится в `app_user_roles`
с составным PK (app_user_id, role). Это роли сотрудников приложения, независимые от OrganizationRole.
Удаление пользователей не реализовано, исторические ссылки сохраняются при деактивации.

`Project.responsibleEngineers` — M:N к AppUser через `project_responsible_engineers` с составным PK
(project_id, app_user_id) и индексом по сотруднику. Назначает ADMIN из активных ведущих инженеров.
Ведущий инженер при создании проекта автоматически назначается сам. Историческая связь с неактивным
пользователем или пользователем без LEAD_ENGINEER прав записи не дает. Миграция не назначает старые проекты.

`SupplierDelivery` дополнен nullable createdById, createdByName, editedById, editedByName, editedAt.
Существующий createdAt — время регистрации, receivedDate — фактическая дата прихода. ID имеют FK на app_users;
имена являются снимками на момент операции. Сервер игнорирует переданное из формы авторство, при исправлении
сохраняет первоначального автора и записывает последнего редактора. Старые NULL не заполняются вымышленным автором.
Регистрация блокирует счёт, затем затронутые закупки по ID. Исправление и удаление блокируют также приход с проверкой revision. Уменьшение прихода и подтверждение передачи синхронизируются на строках project_items по ID. Сумма приходов после уменьшения должна покрывать подтверждённые акты по всем распределениям позиции. Накладные не фиксируют факт передачи в цех.

`SupplierInvoice` дополнен createdById и nullable paymentSubmittedById, paymentSubmittedByName,
paymentSubmittedAt. Первый определяет право ведущего инженера на новый счет без строк; после присоединения
строк доступ к общей части определяется всеми проектами счета. Остальные поля фиксируют сотрудника,
снимок его имени и время передачи в оплату. paymentSubmittedDate сохраняется отдельно от даты оплаты.
Для исторических счетов автор остается NULL. Общие операции блокируют счет и затронутые закупки,
повторно проверяя состав проектов перед изменением; строковые операции сохраняют чужие строки.

Техническая таблица `security_settings` содержит постоянную строку для сериализации bootstrap и изменений
учетных записей. Она не хранит пароли, права, вычисляемые статусы или показатели рабочего стола.
Миграция `029-users-and-access.yaml` добавляет эти таблицы, FK и поля без изменения исторического авторства.
Полная [матрица прав и политика межпроектных операций](access-control.md) описаны отдельно.

## Фактическая оплата SupplierInvoice

Миграция 030 добавляет paidDate (дата платежа), paymentConfirmedAt (момент регистрации), paymentConfirmedById (ссылка на AppUser по payment_confirmed_by_id) и paymentConfirmedByName (снимок имени). Вся группа пуста либо заполнена при наличии paymentSubmittedDate. Индекс по датам оплаты и передачи поддерживает выборку реестра. Старые записи остаются без отметок.

До передачи счёт не заказан. После передачи до подтверждения ожидает оплаты. Подтверждение под блокировкой счёта сохраняет аудит и пересчитывает относительные сроки строк в одной транзакции. День отсчёта не включается. Фиксированная дата не меняется, отсутствующий срок остаётся пустым.

Регистрация по общему счёту создаёт по одному документу на закупку в общей транзакции. Автор, время регистрации, дата и примечание общие. Далее документы независимы. Удаление записывает в receipt_deletions по строке на удалённую позицию с исходным автором, исполнителем, временем, количеством и идентификаторами прихода, закупки, счёта и строки счёта.


Рабочий стол бухгалтера классифицирует переданные счета целиком. До оплаты счёт относится к категории «К оплате» независимо от исторических приходов. После оплаты полностью закрытый счёт завершён, наличие открытой просроченной строки даёт просрочку, остальные ожидают поставки. Срок без даты не создаёт просрочки.

## Contract и ContractLine, этап 3.2

Contract объединяет номер, дату, организацию-заказчика, примечание, ревизию и аудит изменений. Заказчик проекта сохранён только для истории. ContractLine связывает договор с проектом однократно, хранит положительное целое quantity, срок due_date, статус и фактическую дату завершения. Количество установок хранится только здесь. Сумма ACTIVE и COMPLETED даёт договорное количество, COMPLETED — изготовленное, DRAFT — план. CANCELLED исключается. Доступен переход DRAFT → ACTIVE. Завершение до появления снимков не разрешено.

Procurement.contract_line_id допускает NULL для предварительной закупки. Для TransferAct, MaterialTransfer и LaserCuttingOrder связь обязательна. Составные внешние ключи проверяют совпадение проекта. Счёт может охватывать несколько договоров. Принадлежность определяется цепочкой SupplierDeliveryLine → SupplierInvoiceLine → ProcurementLine → Procurement → ContractLine. В заголовке счёта нет дублирующей ссылки. В акте сохраняется источник — распределение либо строка резки того же контекста.

[Расчёты и переход](contracts.md) описывают границы суммирования, проверки и миграцию.

## Этап 3.3. Расчётные представления

Произвольный набор активных ContractLine задаётся контекстом URL. Договорный контекст не зависит от конкретного Project. Иерархия расчётной комплектации образуется из CatalogItem, ContractLine и исходных ProjectItemAllocation. Не вводятся дополнительные сохраняемые комплектации, объединённые закупки или распределения закупочных количеств по подразделам. Массовое создание сохраняет отдельные Procurement с существующими связями и документами; общая сумма счёта вычисляется отдельно от суммы строк выбранного контекста. Схема 034 сохраняется.


## Этапы 5–7: действующие расширения модели

Дополнительные таблицы хранятся через специализированные сервисы, в том числе JDBC; отсутствие одноимённого JPA-класса не означает отсутствия функции.

| Область | Источник схемы и инварианты |
|---|---|
| Шаблоны, подписи, запросы | 037–038: `rfq_templates`, `rfq_defaults`, `rfq_signatures`, `supplier_requests`, `supplier_request_lines`, `supplier_request_letters`. Запрос содержит снимки строк, источников, писем по адресатам. [RFQ](supplier-requests.md). |
| Почтовые аккаунты и SMTP/IMAP | 039–041: личный аккаунт пользователя, секрет AES-GCM; у попыток независимые результаты, исходный MIME и Message-ID, marker UIDVALIDITY/UIDNEXT. [Почта](mail-account.md), [доставка](rfq-mail-delivery.md). |
| Передача счетов | 042–043: пакет отправки и связи со счетами, общие адресаты бухгалтерии. Одна отправка охватывает несколько счетов; снимок тела и вложений, SMTP фиксирует передачу, IMAP не меняет статусы. [Счета](invoice-payment-mail.md). |
| Рабочий RFQ | 044: `procurement_lines.rfq_covered`, `procurements.rfq_generation`, `procurement_rfq_events`, привязки и поколения исходящих писем. Отмена/изменения не переписывают историю. [Редактор закупки](procurement-lines-editor.md). |
| Отмена передачи | 045: `invoice_payment_cancellations`, ревизия передачи в `invoice_mail_bills`; текущий статус отделён от истории. |
| Стоимость | 046: поля курса в SupplierInvoice; стоимость и оценка вычисляются `ProjectCostCalculationService`, цена — из строк счетов, не отдельного прайс-листа. [Стоимость](cost-analysis.md). |
| Импорт и единицы | 047–048: журнал/сопоставления импорта, настраиваемый шаг и provenance единиц снимков RFQ/удалённых приходов. [Импорт](catalog-import.md), [единицы](measurement-units.md). |
| Обслуживание | 049: журнал очистки и резервирования; `MaintenanceCatalog` содержит точные списки рабочих и сохраняемых таблиц. [Очистка](system-maintenance.md). |
| Универсальные письма | 050–052: группы, индивидуальные письма, вложения (один набор на рассылку в БД), категория шаблонов и встроенное изображение. [Рассылки](universal-mail.md). |

Данные файлового хранилища и БД резервируются совместно. Секреты и параметры развёртывания не являются бизнес-данными в открытом виде; ключ шифрования хранится вне БД и архива.
