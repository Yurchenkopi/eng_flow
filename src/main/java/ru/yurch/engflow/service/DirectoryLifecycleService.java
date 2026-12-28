package ru.yurch.engflow.service;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class DirectoryLifecycleService {

    public enum Directory {

        ITEMS("catalog_items", "/catalog-items"), ORGANIZATIONS("organizations", "/organizations");

        private final String table;
        private final String path;

        Directory(String table, String path) {
            this.table = table;
            this.path = path;
        }

        public String getPath() {
            return path;
        }
    }

    public record Dependency(String label, long count, String path, boolean blocking) {
    }

    public record Entry(long id, String name, List<Dependency> dependencies) {

        public boolean isDeletable() {
            return dependencies.stream().noneMatch(Dependency::blocking);
        }
    }

    public record Preview(List<Entry> entries, List<String> conflicts) {

        public long getDeletable() {
            return entries.stream().filter(Entry::isDeletable).count();
        }
    }

    private record Reference(String table, String column, String label, String path) {
    }

    private static final List<Reference> ORGANIZATION_REFERENCES = List.of(
            new Reference("catalog_items", "manufacturer_id", "Изделия производителя", "/catalog-items"),
            new Reference("contracts", "customer_id", "Договоры заказчика", "/projects"),
            new Reference("projects", "customer_id", "Проекты заказчика", "/projects"),
            new Reference("procurements", "supplier_id", "Закупки (включая удалённые номера)", "/projects"),
            new Reference("supplier_invoices", "supplier_id", "Счета", "/invoices"),
            new Reference("transfer_acts", "manufacturer_organization_id", "Акты", "/projects"),
            new Reference("material_transfers", "recipient_organization_id", "Накладные", "/projects"),
            new Reference("laser_cutting_orders", "manufacturer_organization_id", "Лазерная резка", "/projects"));

    private final NamedParameterJdbcTemplate jdbc;
    private final EntityManager entities;
    private final ProjectItemService projectItems;
    private final ru.yurch.engflow.security.CurrentUserService current;

    public DirectoryLifecycleService(
            NamedParameterJdbcTemplate jdbc,
            EntityManager entities,
            ProjectItemService projectItems,
            ru.yurch.engflow.security.CurrentUserService current) {
        this.current = current;
        this.jdbc = jdbc;
        this.entities = entities;
        this.projectItems = projectItems;
    }

    public Preview preview(Directory directory, List<Long> selection) {
        List<Long> ids = ids(selection);
        Map<Long, List<Dependency>> dependencies = new LinkedHashMap<>();
        ids.forEach(id -> dependencies.put(id, new ArrayList<>()));
        if (directory == Directory.ORGANIZATIONS) {
            for (Reference reference : ORGANIZATION_REFERENCES) {
                collect(dependencies, "select " + reference.column + " owner,count(*) total from " + reference.table
                        + " where " + reference.column + " in (:ids) group by " + reference.column,
                        reference.label, reference.path, true, ids);
            }
            collect(dependencies, "select organization_id owner,count(*) total from contacts where organization_id in (:ids)"
                    + " group by organization_id", "Контакты будут удалены", "/organizations", false, ids);
            collect(dependencies, "select supplier_id owner,count(*) total from item_suppliers where supplier_id in (:ids)"
                    + " group by supplier_id", "Справочные связи поставщика будут удалены", "/catalog-items", false, ids);
            collect(dependencies, "select organization_id owner,count(*) total from catalog_import_supplier_aliases"
                    + " where organization_id in (:ids)"
                    + " group by organization_id", "Сопоставления названий поставщика при импорте будут удалены", "/catalog-items/import",
                    false, ids);
        } else {
            collect(dependencies, "select catalog_item_id owner,count(*) total from project_items where catalog_item_id in (:ids)"
                    + " group by catalog_item_id", "Комплектация проектов, включая завершённые", "/projects", true, ids);
            collect(dependencies, """
                    select pi.catalog_item_id owner,count(*) total from procurement_lines pl
                    join project_items pi on pi.id=pl.project_item_id where pi.catalog_item_id in (:ids) group by pi.catalog_item_id
                    """, "Строки закупок", "/projects", true, ids);
            collect(dependencies, """
                    select pi.catalog_item_id owner,count(*) total from supplier_invoice_lines il
                    join procurement_lines pl on pl.id=il.procurement_line_id join project_items pi on pi.id=pl.project_item_id
                    where pi.catalog_item_id in (:ids) group by pi.catalog_item_id
                    """, "Строки счетов", "/invoices", true, ids);
            collect(dependencies, """
                    select pi.catalog_item_id owner,count(*) total from supplier_delivery_lines dl
                    join procurement_lines pl on pl.id=dl.procurement_line_id join project_items pi on pi.id=pl.project_item_id
                    where pi.catalog_item_id in (:ids) group by pi.catalog_item_id
                    """, "Строки приходов", "/projects", true, ids);
            collect(dependencies, """
                    select pi.catalog_item_id owner,count(*) total from transfer_act_items ai
                    join project_item_allocations a on a.id=ai.project_item_allocation_id join project_items pi on pi.id=a.project_item_id
                    where pi.catalog_item_id in (:ids) group by pi.catalog_item_id
                    """, "Строки актов", "/projects", true, ids);
            collect(dependencies, """
                    select pi.catalog_item_id owner,count(*) total from material_transfer_items mi
                    join project_items pi on pi.id=mi.project_item_id where pi.catalog_item_id in (:ids) group by pi.catalog_item_id
                    """, "Строки накладных", "/projects", true, ids);
            collect(dependencies, "select catalog_item_id owner,count(*) total from item_suppliers where catalog_item_id in (:ids)"
                    + " group by catalog_item_id", "Связи поставщиков будут удалены", "/catalog-items", false, ids);
            collect(dependencies, """
                    select owner,count(*) total from (
                        select first_catalog_item_id owner from catalog_item_analogs
                        union all select second_catalog_item_id owner from catalog_item_analogs) refs
                    where owner in (:ids) group by owner
                    """, "Связи аналогов будут удалены", "/catalog-items", false, ids);
        }
        List<Entry> entries = jdbc.query("select id,name from " + directory.table + " where id in (:ids) order by id",
                Map.of("ids", ids), (row, index) -> new Entry(row.getLong(1), row.getString(2), dependencies.get(row.getLong(1))));
        if (entries.size() != ids.size()) {
            throw new IllegalArgumentException("Часть выбранных записей уже удалена. Обновите справочник");
        }
        return new Preview(entries, List.of());
    }

    private void collect(Map<Long, List<Dependency>> result, String sql, String label, String path, boolean blocking, List<Long> ids) {
        jdbc.query(sql, Map.of("ids", ids), row -> {
            long id = row.getLong("owner");
            result.get(id).add(new Dependency(label, row.getLong("total"), path, blocking));
        });
    }

    @Transactional
    public int deleteAvailable(Directory directory, List<Long> selection) {
        lock(directory, ids(selection));
        Preview preview = preview(directory, selection);
        List<Long> allowed = preview.entries.stream().filter(Entry::isDeletable).map(Entry::id).toList();
        if (allowed.isEmpty()) {
            return 0;
        }
        Map<String, Object> parameters = Map.of("ids", allowed);
        if (directory == Directory.ITEMS) {
            jdbc.update("delete from catalog_item_analogs where first_catalog_item_id in (:ids) or second_catalog_item_id in (:ids)",
                    parameters);
            jdbc.update("delete from item_suppliers where catalog_item_id in (:ids)", parameters);
        } else {
            jdbc.update("delete from contacts where organization_id in (:ids)", parameters);
            jdbc.update("delete from item_suppliers where supplier_id in (:ids)", parameters);
            jdbc.update("delete from organization_roles where organization_id in (:ids)", parameters);
        }
        int deleted = jdbc.update("delete from " + directory.table + " where id in (:ids)", parameters);
        entities.clear();
        return deleted;
    }

    @Transactional
    public void archive(Directory directory, List<Long> selection, boolean archived) {
        List<Long> ids = ids(selection);
        lock(directory, ids);
        Map<String, Object> parameters = new java.util.HashMap<>();
        parameters.put("ids", ids);
        parameters.put("date", archived ? java.sql.Timestamp.from(Instant.now()) : null);
        jdbc.update("update " + directory.table + " set archived_at=:date where id in (:ids)", parameters);
        entities.clear();
    }

    public Preview mergePreview(Directory directory, List<Long> selection, long primary) {
        List<Long> ids = ids(selection);
        if (ids.size() < 2 || !ids.contains(primary)) {
            throw new IllegalArgumentException("Выберите минимум две записи и основную запись из выбранных");
        }
        List<String> conflicts = new ArrayList<>();
        Map<String, Object> params = Map.of("ids", ids);
        if (directory == Directory.ORGANIZATIONS) {
            if (count("""
                    select count(*) from (select number from contracts where customer_id in (:ids)
                    group by number having count(*)>1) duplicates
                    """, params) > 0) {
                conflicts.add("У заказчиков совпадают номера договоров. Проверьте реквизиты до объединения");
            }
            if (count("""
                    select count(*) from (select project_id,sequence_number from procurements where supplier_id in (:ids)
                    group by project_id,sequence_number having count(*)>1) collisions
                    """, params) > 0) {
                conflicts.add("Совпадают номера закупок одного проекта. Требуется отдельное согласование нумерации");
            }
            if (count("""
                    select count(*) from (select invoice_number from supplier_invoices where supplier_id in (:ids)
                    group by invoice_number having count(distinct supplier_id)>1) collisions
                    """, params) > 0) {
                conflicts.add("Совпадают номера счетов. Разные счета автоматически не объединяются");
            }
        } else {
            if (count("select count(distinct measurement_unit_id) from catalog_items where id in (:ids)", params) > 1) {
                conflicts.add("Различаются единицы измерения");
            }
            if (count("""
                    select count(*) from (select pl.procurement_id from procurement_lines pl
                    join project_items pi on pi.id=pl.project_item_id where pi.catalog_item_id in (:ids)
                    group by pl.procurement_id having count(*)>1) collisions
                    """, params) > 0) {
                conflicts.add("В одной закупке используются несколько объединяемых изделий");
            }
        }
        String grouping = directory == Directory.ITEMS ? "supplier_id" : "catalog_item_id";
        String owner = directory == Directory.ITEMS ? "catalog_item_id" : "supplier_id";
        if (count("select count(*) from (select " + grouping + " from item_suppliers where " + owner
                + " in (:ids) and supplier_article is not null and trim(supplier_article)<>'' group by " + grouping
                + " having count(distinct supplier_article)>1) collisions", params) > 0) {
            conflicts.add("Различаются артикулы одного изделия у поставщика. Исправьте связи перед объединением");
        }
        return new Preview(preview(directory, selection).entries, conflicts);
    }

    public List<Map<String, Object>> properties(Directory directory, List<Long> selection) {
        if (directory == Directory.ITEMS) {
            return jdbc.queryForList("""
                    select c.id,c.name,c.designation,c.manufacturer_id,c.manufacturer,c.notes,c.archived_at,
                    coalesce(nullif(o.short_name,''),o.name,c.manufacturer) maker_name from catalog_items c
                    left join organizations o on o.id=c.manufacturer_id where c.id in (:ids) order by c.id
                    """, Map.of("ids", ids(selection)));
        }
        String fields = "id,name,short_name,inn,notes,archived_at";
        return jdbc.queryForList("select " + fields + " from " + directory.table + " where id in (:ids) order by id",
                Map.of("ids", ids(selection)));
    }

    @Transactional
    public void merge(Directory directory, List<Long> selection, long primary, Map<String, String> chosen) {
        List<Long> ids = ids(selection);
        lock(directory, ids);
        Preview preview = mergePreview(directory, ids, primary);
        if (!preview.conflicts.isEmpty()) {
            throw new IllegalArgumentException(String.join(". ", preview.conflicts));
        }
        List<Map<String, Object>> properties = properties(directory, ids);
        String[] fields = directory == Directory.ITEMS
                ? new String[]{"name", "designation", "manufacturer_id", "manufacturer", "notes"}
                : new String[]{"name", "short_name", "inn", "notes"};
        Map<String, Object> parameters = new java.util.HashMap<>();
        parameters.put("primary", primary);
        List<String> updates = new ArrayList<>();
        for (String field : fields) {
            String sourceKey = "manufacturer".equals(field) ? "manufacturer_id" : field;
            long source = Long.parseLong(chosen.getOrDefault(sourceKey, Long.toString(primary)));
            Object value = properties.stream().filter(row -> ((Number) row.get("id")).longValue() == source)
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("Недопустимый источник свойства")).get(field);
            parameters.put(field, value);
            updates.add(field + "=:" + field);
        }
        jdbc.update("update " + directory.table + " set " + String.join(",", updates) + " where id=:primary", parameters);
        entities.clear();
        for (Long source : ids) {
            if (source == primary) {
                continue;
            }
            mergeSuppliers(directory, source, primary);
            if (directory == Directory.ORGANIZATIONS) {
                Map<String, Object> transfer = Map.of("source", source, "primary", primary);
                if (jdbc.queryForList("""
                        select paid_date is not null from supplier_invoices where supplier_id=:source order by id for update
                        """, transfer, Boolean.class).contains(true)) {
                    throw new IllegalStateException("Нельзя заменить поставщика оплаченного счёта");
                }
                jdbc.update("""
                        insert into organization_roles(organization_id,role)
                        select :primary,r.role from organization_roles r where r.organization_id=:source
                        and not exists(select 1 from organization_roles p where p.organization_id=:primary and p.role=r.role)
                        """, transfer);
                jdbc.update("""
                        delete from contacts s where s.organization_id=:source and exists (
                            select 1 from contacts p where p.organization_id=:primary and p.full_name=s.full_name
                            and coalesce(p.position,'')=coalesce(s.position,'') and coalesce(p.email,'')=coalesce(s.email,'')
                            and coalesce(p.phone,'')=coalesce(s.phone,'') and coalesce(p.notes,'')=coalesce(s.notes,'')
                            and p.is_primary=s.is_primary)
                        """, transfer);
                jdbc.update("update contacts set organization_id=:primary where organization_id=:source", transfer);
                jdbc.update("update catalog_import_supplier_aliases set organization_id=:primary where organization_id=:source",
                        transfer);
                jdbc.update("""
                        update contracts set revision=revision+1,updated_at=current_timestamp,updated_by_id=:actor
                        where customer_id=:source
                        """, Map.of("source", source, "actor", current.require().id()));
                for (Reference reference : ORGANIZATION_REFERENCES) {
                    jdbc.update("update " + reference.table + " set " + reference.column + "=:primary where "
                            + reference.column + "=:source", transfer);
                }
                jdbc.update("delete from organization_roles where organization_id=:source", transfer);
            } else {
                projectItems.moveCatalogReferences(source, primary);
                entities.flush();
                mergeAnalogs(source, primary);
            }
            jdbc.update("delete from " + directory.table + " where id=:source", Map.of("source", source));
        }
        entities.clear();
    }

    private void mergeSuppliers(Directory directory, long source, long primary) {
        String owner = directory == Directory.ITEMS ? "catalog_item_id" : "supplier_id";
        String other = directory == Directory.ITEMS ? "supplier_id" : "catalog_item_id";
        List<Map<String, Object>> links = jdbc.queryForList("select * from item_suppliers where " + owner + "=:source order by id",
                Map.of("source", source));
        Map<Object, Map<String, Object>> targets = new java.util.HashMap<>();
        jdbc.queryForList("select * from item_suppliers where " + owner + "=:primary", Map.of("primary", primary))
                .forEach(link -> targets.put(link.get(other), link));
        for (Map<String, Object> link : links) {
            Map<String, Object> params = new java.util.HashMap<>();
            params.put("primary", primary);
            params.put("other", link.get(other));
            params.put("id", link.get("id"));
            Map<String, Object> target = targets.get(link.get(other));
            if (target == null) {
                jdbc.update("update item_suppliers set " + owner + "=:primary where id=:id", params);
            } else {
                params.put("target", target.get("id"));
                params.put("article", text(target.get("supplier_article")).isBlank()
                        ? link.get("supplier_article")
                        : target.get("supplier_article"));
                params.put("notes", combine(target.get("notes"), link.get("notes")));
                jdbc.update("update item_suppliers set supplier_article=:article,notes=:notes where id=:target", params);
                jdbc.update("delete from item_suppliers where id=:id", params);
            }
        }
    }

    private void mergeAnalogs(long source, long primary) {
        List<Map<String, Object>> links = jdbc.queryForList("select * from catalog_item_analogs where first_catalog_item_id=:id"
                + " or second_catalog_item_id=:id", Map.of("id", source));
        jdbc.update("delete from catalog_item_analogs where first_catalog_item_id=:id or second_catalog_item_id=:id", Map.of("id", source));
        java.util.Set<Long> related = new java.util.HashSet<>();
        jdbc.query("select first_catalog_item_id,second_catalog_item_id from catalog_item_analogs"
                + " where first_catalog_item_id=:id or second_catalog_item_id=:id", Map.of("id", primary),
                (org.springframework.jdbc.core.RowCallbackHandler) row -> related.add(
                        row.getLong(1) == primary ? row.getLong(2) : row.getLong(1)));
        for (Map<String, Object> link : links) {
            long first = ((Number) link.get("first_catalog_item_id")).longValue();
            long second = ((Number) link.get("second_catalog_item_id")).longValue();
            long other = first == source ? second : first;
            if (other == primary || !related.add(other)) {
                continue;
            }
            long low = Math.min(primary, other);
            long high = Math.max(primary, other);
            Map<String, Object> params = Map.of("low", low, "high", high);
            jdbc.update("insert into catalog_item_analogs(first_catalog_item_id,second_catalog_item_id,created_at)"
                    + " values (:low,:high,current_timestamp)", params);
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String combine(Object first, Object second) {
        String left = text(first);
        String right = text(second);
        return left.isBlank() ? right : right.isBlank() || left.equals(right) ? left : left + "\n" + right;
    }

    private long count(String sql, Map<String, ?> parameters) {
        return jdbc.queryForObject(sql, parameters, Long.class);
    }

    private void lock(Directory directory, List<Long> ids) {
        entities.flush();
        var locked = jdbc.queryForList("select id from " + directory.table + " where id in (:ids) order by id for update",
                Map.of("ids", ids));
        if (locked.size() != ids.size()) {
            throw new IllegalArgumentException("Часть записей уже удалена. Обновите справочник");
        }
    }

    private List<Long> ids(List<Long> selection) {
        if (selection == null || selection.isEmpty() || selection.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Выберите записи");
        }
        return new ArrayList<>(new LinkedHashSet<>(selection));
    }
}
