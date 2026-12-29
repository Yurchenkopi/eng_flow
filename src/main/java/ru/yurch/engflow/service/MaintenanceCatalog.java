package ru.yurch.engflow.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;

final class MaintenanceCatalog {

    record WorkTable(String name, String label) {
    }

    static final List<WorkTable> WORK = List.of(
            new WorkTable("projects", "Проекты"),
            new WorkTable("contracts", "Договоры"),
            new WorkTable("contract_lines", "Строки договоров"),
            new WorkTable("project_assemblies", "Разделы проектов"),
            new WorkTable("project_subsections", "Подразделы проектов"),
            new WorkTable("project_items", "Позиции комплектации"),
            new WorkTable("project_item_allocations", "Распределения по разделам"),
            new WorkTable("project_responsible_engineers", "Ответственные по проектам"),
            new WorkTable("catalog_items", "Изделия"),
            new WorkTable("catalog_item_analogs", "Аналоги изделий"),
            new WorkTable("organizations", "Организации"),
            new WorkTable("organization_roles", "Роли организаций"),
            new WorkTable("contacts", "Контактные лица"),
            new WorkTable("item_suppliers", "Поставщики изделий"),
            new WorkTable("procurements", "Закупки"),
            new WorkTable("procurement_lines", "Позиции закупок"),
            new WorkTable("procurement_rfq_events", "История запросов по закупкам"),
            new WorkTable("supplier_requests", "Запросы поставщикам"),
            new WorkTable("supplier_request_lines", "Позиции запросов"),
            new WorkTable("supplier_request_letters", "Письма поставщикам"),
            new WorkTable("universal_mail_batches", "Универсальные рассылки"),
            new WorkTable("universal_mail_letters", "Универсальные письма"),
            new WorkTable("universal_mail_files", "Вложения универсальных писем"),
            new WorkTable("supplier_invoices", "Счета"),
            new WorkTable("supplier_invoice_lines", "Позиции счетов"),
            new WorkTable("invoice_payment_cancellations", "Отмены оплат"),
            new WorkTable("invoice_mail_batches", "Передачи счетов в бухгалтерию"),
            new WorkTable("invoice_mail_bills", "Счета в письмах"),
            new WorkTable("invoice_mail_projects", "Проекты в письмах"),
            new WorkTable("supplier_deliveries", "Поставки"),
            new WorkTable("supplier_delivery_lines", "Позиции поставок"),
            new WorkTable("receipt_deletions", "История удаления поступлений"),
            new WorkTable("material_transfers", "Накладные"),
            new WorkTable("material_transfer_items", "Позиции накладных"),
            new WorkTable("material_transfer_invoice_allocations", "Привязки накладных к счетам"),
            new WorkTable("transfer_acts", "Акты"),
            new WorkTable("transfer_act_items", "Позиции актов"),
            new WorkTable("transfer_act_number_sequences", "Годовые счётчики актов"),
            new WorkTable("laser_cutting_orders", "Заказы лазерной резки"),
            new WorkTable("laser_cutting_items", "Позиции лазерной резки"),
            new WorkTable("catalog_import_runs", "Импорты справочников"),
            new WorkTable("catalog_import_files", "Списки файлов импортов"),
            new WorkTable("catalog_import_changes", "Результаты импорта"),
            new WorkTable("catalog_import_supplier_aliases", "Соответствия поставщикам"));
    static final List<String> PRESERVE = List.of(
            "accounting_recipients",
            "app_user_roles",
            "app_users",
            "catalog_import_mappings",
            "catalog_import_mutex",
            "databasechangelog",
            "databasechangeloglock",
            "mail_accounts",
            "measurement_units",
            "rfq_defaults",
            "rfq_signatures",
            "rfq_templates",
            "security_settings",
            "system_maintenance_operations");
    private static final Set<String> ALLOWED_VIEWS = Set.of("rfq_registered_lines", "rfq_purchase_coverage", "rfq_demand_coverage");
    private final JdbcTemplate db;
    private final String schema;

    MaintenanceCatalog(JdbcTemplate db) {
        this.db = db;
        String name = db.queryForObject("select current_schema", String.class);
        if (name == null || !name.matches("[a-z_][a-z_0-9]*")) {
            throw new IllegalStateException("Не удалось определить рабочую схему.");
        }
        schema = "\"" + name + "\".";
    }

    String table(String name) {
        // Only internal, explicitly classified names enter this method.
        return schema + name;
    }

    List<SystemMaintenanceService.CountRow> counts() {
        var result = new ArrayList<SystemMaintenanceService.CountRow>();
        for (var entry : WORK) {
            long count = db.queryForObject("select count(*) from " + table(entry.name()), Long.class);
            result.add(new SystemMaintenanceService.CountRow(entry.name(), entry.label(), count));
        }
        return result;
    }

    private Set<String> allTables() {
        var names = new TreeSet<>(PRESERVE);
        WORK.forEach(entry -> names.add(entry.name()));
        return names;
    }

    void verifyVisibleSchema() {
        var tables = new TreeSet<>(db.queryForList("""
                select table_name from information_schema.tables where table_schema=current_schema and table_type<>'VIEW'
                """, String.class));
        if (!allTables().equals(tables)) {
            throw new IllegalStateException("Состав таблиц изменился. Предпросмотр и очистка заблокированы.");
        }
    }

    void lockAndValidate() {
        var actual = new TreeSet<>(db.queryForList("""
                select relname from pg_catalog.pg_class where relnamespace=current_schema::regnamespace
                and relkind in ('r','p','m','f')
                """, String.class));
        if (!actual.equals(allTables())) {
            throw new IllegalStateException("Состав таблиц не соответствует проверенной версии EngFlow. Очистка заблокирована.");
        }
        if (!ALLOWED_VIEWS.equals(Set.copyOf(db.queryForList("""
                select relname from pg_catalog.pg_class where relnamespace=current_schema::regnamespace and relkind='v'
                """, String.class)))) {
            throw new IllegalStateException("Состав представлений не соответствует проверенной версии EngFlow.");
        }
        // pg_dump takes ACCESS SHARE; it is compatible with this lock. Concurrent
        // changes are not.
        db.execute("set local lock_timeout = '5s'");
        db.execute("lock table " + String.join(",", allTables().stream().map(this::table).toList()) + " in share row exclusive mode");
        verifyVisibleSchema();
        Integer custom = db.queryForObject("""
                select count(*) from pg_catalog.pg_trigger t join pg_catalog.pg_class c on c.oid=t.tgrelid
                where c.relnamespace=current_schema::regnamespace and not t.tgisinternal and (t.tgtype::int & 32) <> 0
                """, Integer.class);
        if (custom != null && custom != 0) {
            throw new IllegalStateException("Обнаружен нештатный триггер очистки. Операция заблокирована.");
        }
    }

    Map<String, String> systemSnapshot() {
        var result = new LinkedHashMap<String, String>();
        for (String name : PRESERVE) {
            // Compare whole rows, including IDs and settings, on the server. No secret
            // values leave the DB.
            String sql = "select count(*) || ':' || coalesce(sum(hashtextextended(to_jsonb(t)::text, 0)::numeric),0)"
                    + " from " + table(name) + " t";
            String fingerprint = db.queryForObject(sql, String.class);
            result.put(name, fingerprint);
        }
        return result;
    }

    void emptyWorkTables() {
        // One closed FK set, no cascades. Only sequences OWNED BY these tables are
        // restarted.
        String relations = String.join(",", WORK.stream().map(t -> "only " + table(t.name())).toList());
        db.execute("truncate table " + relations + " restart identity restrict");
        if (counts().stream().anyMatch(row -> row.count() != 0)) {
            throw new IllegalStateException("После очистки остались рабочие строки.");
        }
    }
}
