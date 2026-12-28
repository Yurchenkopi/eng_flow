package ru.yurch.engflow.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.ItemSupplier;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.CatalogImportExcel.Mapping;
import ru.yurch.engflow.service.CatalogImportExcel.SourceRow;

/** Two-phase reference-directory import. Preview does not persist anything. */
@Service
@Transactional(readOnly = true)
public class CatalogImportService {

    public record UnitOption(Long id, String name, boolean active) {
    }

    public record ItemOption(Long id, String designation, String name, Long unitId, String unit, String manufacturer,
            boolean archived) {
    }

    public record OrganizationOption(Long id, String name, String shortName, boolean supplier, boolean archived) {
    }

    public record SupplierProposal(String sourceName, String name, String action, Long organizationId,
            List<OrganizationOption> candidates, boolean review, String warning) {
    }

    public record Group(String key, String designation, String name, Long unitId, String unit, List<SourceRow> sources,
            List<ItemOption> candidates, Long existingId, List<SupplierProposal> suppliers, String status, boolean review,
            String warning) {
    }

    public record Preview(List<Group> groups, List<UnitOption> units, List<OrganizationOption> organizations,
            List<String> files, int sourceCount, String version) {
    }

    public record Decision(String key, boolean selected, String action, Long itemId, String designation, String name,
            Long unitId, List<SupplierDecision> suppliers, boolean confirmed) {
    }

    public record SupplierDecision(String sourceName, String name, String action, Long organizationId, boolean rememberAlias) {
    }

    public record JournalChange(String type, Long itemId, Long organizationId, String label) {
    }

    public record Result(long id, int createdItems, int existingItems, int createdOrganizations, int addedSupplierRoles,
            int addedLinks, int savedAliases, int skipped, int sourceRows, List<String> files, OffsetDateTime occurredAt,
            String actor, List<JournalChange> changes) {
    }

    private record Link(long item, long organization) {
    }

    private static final String CREATE = "CREATE";
    private static final String USE_EXISTING = "USE_EXISTING";
    private static final String SKIP = "SKIP";
    private static final String REVIEW = "REVIEW";
    private static final String NEW = "NEW";
    private static final String EXISTING = "EXISTING";
    private final JdbcTemplate db;
    private final CatalogItemService catalog;
    private final OrganizationService organizations;
    private final ItemSupplierService links;
    private final MeasurementUnitService units;
    private final CurrentUserService users;

    public CatalogImportService(
            JdbcTemplate db,
            CatalogItemService catalog,
            OrganizationService organizations,
            ItemSupplierService links,
            MeasurementUnitService units,
            CurrentUserService users) {
        this.db = db;
        this.catalog = catalog;
        this.organizations = organizations;
        this.links = links;
        this.units = units;
        this.users = users;
    }

    private CurrentUserService.Actor requireAdmin() {
        var user = users.require();
        if (!user.has(ru.yurch.engflow.model.UserRole.ADMIN)) {
            throw new AccessDeniedException("Массовый импорт справочников доступен администратору");
        }
        return user;
    }

    public Preview preview(List<SourceRow> rows) {
        requireAdmin();
        return preview(rows, snapshot());
    }

    private Preview preview(List<SourceRow> rows, Snapshot directory) {
        if (rows == null || rows.isEmpty() || rows.size() > CatalogImportExcel.MAX_ROWS) {
            throw new IllegalArgumentException("Для импорта требуется от 1 до 10 000 исходных строк");
        }
        Map<String, List<SourceRow>> grouped = new LinkedHashMap<>();
        for (var row : rows) {
            String key = itemKey(row.designation(), row.name());
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        }
        List<Group> groups = grouped.entrySet().stream().map(entry -> group(entry.getKey(), entry.getValue(), directory)).toList();
        var activeUnits = directory.units.values().stream().filter(UnitOption::active).toList();
        return new Preview(groups, activeUnits, List.copyOf(directory.organizations.values()),
                rows.stream().map(SourceRow::fileName).distinct().toList(), rows.size(), directory.version);
    }

    private Group group(String key, List<SourceRow> rows, Snapshot directory) {
        SourceRow first = rows.getFirst();
        String designation = first.designation().strip();
        String name = rows.stream().map(SourceRow::name).filter(value -> !value.isBlank()).findFirst().orElse("").strip();
        Set<String> warnings = new LinkedHashSet<>();
        if (designation.isBlank()) {
            warnings.add("Нет обозначения: проверьте сопоставление по наименованию");
        }
        if (name.isBlank() || name.length() > 255 || designation.length() > 255) {
            warnings.add("Проверьте обязательное наименование и длину полей (до 255 символов)");
        }
        if (rows.stream().map(row -> norm(row.name())).distinct().count() > 1) {
            warnings.add("В исходных строках различаются наименования");
        }
        var exact = directory.itemsByKey.getOrDefault(key, List.of());
        var candidates = new ArrayList<>(exact);
        if (exact.isEmpty() && !designation.isBlank()) {
            directory.items.values().stream().filter(item -> similar(designation, item.designation())).limit(5)
                    .forEach(candidates::add);
            if (!candidates.isEmpty()) {
                warnings.add("Есть похожие обозначения; автоматическое объединение не выполняется");
            }
        }
        ItemOption existing = exact.size() == 1 && !exact.getFirst().archived() ? exact.getFirst() : null;
        if (exact.size() > 1 || exact.stream().anyMatch(ItemOption::archived)) {
            warnings.add("Несколько совпадений или изделие в архиве");
        }
        if (existing != null && !norm(existing.name()).equals(norm(name))) {
            warnings.add("Наименование отличается от существующего изделия");
        }

        Set<String> hintedUnits = new LinkedHashSet<>();
        boolean uncertainUnit = false;
        for (var row : rows) {
            var hint = CatalogImportExcel.unitHint(row.name(), row.quantity(), directory::unitName);
            if (hint.review()) {
                uncertainUnit = true;
                if (hint.warning() != null && !hint.warning().isBlank()) {
                    warnings.add(hint.warning());
                }
            }
            if (hint.unit() != null && !hint.unit().isBlank()) {
                hintedUnits.add(hint.unit());
            }
        }
        String proposedUnit = hintedUnits.size() == 1 ? hintedUnits.iterator().next() : "шт.";
        if (uncertainUnit && existing == null) {
            warnings.add("Проверьте единицу измерения");
        }
        if (hintedUnits.size() > 1) {
            warnings.add("В исходных строках различаются предполагаемые единицы");
        }
        UnitOption unit = existing != null ? directory.units.get(existing.unitId()) : directory.unit(proposedUnit);
        if (existing != null && (hintedUnits.stream().anyMatch(h -> !norm(h).equals(norm(existing.unit()))
                && !norm(h).equals("шт.") && !norm(h).equals("шт"))
                || rows.stream().anyMatch(row -> explicitlyPieces(row.quantity())
                        && !Set.of("шт", "шт.").contains(norm(existing.unit()))))) {
            warnings.add("Проверьте предполагаемую единицу; существующая единица не изменяется");
        }
        if (unit == null) {
            unit = directory.unit("шт.");
            warnings.add("Предлагаемая единица отсутствует в справочнике");
        }
        if (unit == null) {
            warnings.add("Выберите единицу измерения");
        }

        Map<String, SupplierProposal> supplierProposals = new LinkedHashMap<>();
        for (var row : rows) {
            var parts = CatalogImportExcel.suppliers(row.supplier());
            if (parts.ambiguous()) {
                if (!row.supplier().isBlank()) {
                    var proposal = new SupplierProposal(row.supplier(), row.supplier(), "", null, List.of(), true,
                            Objects.requireNonNullElse(parts.warning(), "Разделите поставщиков вручную"));
                    supplierProposals.putIfAbsent(norm(row.supplier()), proposal);
                }
            } else {
                for (String part : parts.names()) {
                    supplierProposals.computeIfAbsent(norm(part), ignored -> supplier(part, directory));
                }
            }
        }
        for (var supplier : supplierProposals.values()) {
            if (supplier.review()) {
                warnings.add("Проверьте поставщиков");
            }
        }
        boolean review = !warnings.isEmpty();
        return new Group(key, designation, name, unit == null ? null : unit.id(), unit == null ? "" : unit.name(),
                List.copyOf(rows), List.copyOf(candidates), existing == null ? null : existing.id(),
                List.copyOf(supplierProposals.values()), review ? REVIEW : existing == null ? NEW : EXISTING, review,
                String.join("; ", warnings));
    }

    private SupplierProposal supplier(String source, Snapshot directory) {
        var exact = directory.organizationMatches(source);
        Long alias = directory.aliases.get(norm(source));
        if (alias != null) {
            OrganizationOption target = directory.organizations.get(alias);
            if (target != null && !target.archived() && target.supplier()) {
                return new SupplierProposal(source, source, USE_EXISTING, target.id(), List.of(target), false, "");
            }
        }
        if (exact.size() == 1 && !exact.getFirst().archived()) {
            var target = exact.getFirst();
            return new SupplierProposal(source, source, USE_EXISTING, target.id(), exact, !target.supplier(),
                    target.supplier() ? "" : "Организации будет добавлена роль поставщика");
        }
        if (!exact.isEmpty() || alias != null) {
            return new SupplierProposal(source, source, "", null, exact, true, "Неоднозначное совпадение или организация в архиве");
        }
        var suggestions = directory.organizations.values().stream().filter(org -> similar(source, org.name())
                || similar(source, org.shortName())).limit(5).toList();
        boolean review = !suggestions.isEmpty() || source.length() > 255;
        return new SupplierProposal(source, source, CREATE, null, suggestions, review,
                review ? "Проверьте похожие организации или длину наименования" : "");
    }

    @Transactional
    public Result commit(
            List<SourceRow> rows,
            List<Decision> decisions,
            List<String> files,
            Map<String, Mapping> mappingsToRemember,
            String expectedVersion) {
        var actor = requireAdmin();
        lockDirectory();
        var directory = snapshot();
        if (!directory.version.equals(expectedVersion)) {
            throw new IllegalStateException("Данные справочников изменились. Обновите предварительный просмотр");
        }
        var preview = preview(rows, directory);
        if (decisions == null || decisions.size() > preview.groups().size()) {
            throw new IllegalArgumentException("Некорректный выбор строк импорта");
        }
        Map<String, Decision> byKey = new HashMap<>();
        Set<String> keys = new HashSet<>(preview.groups().stream().map(Group::key).toList());
        for (var decision : decisions) {
            if (decision == null || !keys.contains(decision.key()) || byKey.putIfAbsent(decision.key(), decision) != null) {
                throw new IllegalArgumentException("Выбор строк не соответствует предпросмотру");
            }
        }
        if (byKey.values().stream().noneMatch(Decision::selected)) {
            throw new IllegalArgumentException("Выберите хотя бы одно изделие");
        }
        Counters result = new Counters();
        Set<Long> importedExisting = new HashSet<>();
        Map<String, ItemOption> createdInRun = new HashMap<>();
        for (var group : preview.groups()) {
            Decision decision = byKey.get(group.key());
            if (decision == null || !decision.selected()) {
                result.skipped++;
                continue;
            }
            try {
                if (group.review() && !decision.confirmed()) {
                    throw new IllegalArgumentException("Подтвердите решение по спорной позиции");
                }
                ItemOption item = resolveItem(group, decision, directory, createdInRun, importedExisting, result);
                resolveSuppliers(group, decision, directory, item, result);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException((group.designation().isBlank() ? group.name() : group.designation())
                        + ": " + ex.getMessage(), ex);
            }
        }
        if (mappingsToRemember != null && !mappingsToRemember.isEmpty()) {
            if (mappingsToRemember.size() > 50) {
                throw new IllegalArgumentException("Слишком много сохранённых сопоставлений");
            }
            mappingsToRemember.forEach((signature, mapping) -> saveMapping(actor.id(), signature, mapping));
        }
        List<String> names = files == null || files.isEmpty() ? preview.files() : files;
        if (names.size() > 50 || names.stream().anyMatch(name -> name == null || name.isBlank() || name.length() > 255)
                || !new HashSet<>(names).containsAll(preview.files())) {
            throw new IllegalArgumentException("Некорректные наименования исходных файлов");
        }
        return journal(actor, result, preview.sourceCount(), names);
    }

    private ItemOption resolveItem(
            Group group,
            Decision decision,
            Snapshot directory,
            Map<String, ItemOption> createdInRun,
            Set<Long> importedExisting,
            Counters result) {
        if (USE_EXISTING.equals(decision.action())) {
            ItemOption chosen = directory.items.get(decision.itemId());
            if (chosen == null || chosen.archived()) {
                throw new IllegalArgumentException("Выберите действующее изделие");
            }
            boolean proposed = group.candidates().stream().anyMatch(candidate -> candidate.id().equals(chosen.id()));
            if (!proposed && !(decision.confirmed() && itemKey(decision.designation(), decision.name())
                    .equals(itemKey(chosen.designation(), chosen.name())))) {
                throw new IllegalArgumentException("Выбранное изделие не соответствует предложенным совпадениям");
            }
            if (!Objects.equals(decision.unitId(), chosen.unitId()) && !decision.confirmed()) {
                throw new IllegalArgumentException("Единица измерения существующего изделия сохраняется без изменений");
            }
            if (importedExisting.add(chosen.id())) {
                result.existingItems++;
            }
            return chosen;
        }
        if (!CREATE.equals(decision.action())) {
            throw new IllegalArgumentException("Выберите создание либо существующее изделие");
        }
        String designation = clean(decision.designation(), 255, false);
        String name = clean(decision.name(), 255, true);
        String key = itemKey(designation, name);
        UnitOption unit = directory.units.get(decision.unitId());
        if (unit == null || !unit.active()) {
            throw new IllegalArgumentException("Выберите действующую единицу измерения");
        }
        ItemOption created = createdInRun.get(key);
        if (created != null) {
            if (!norm(name).equals(norm(created.name())) || !unit.id().equals(created.unitId())) {
                throw new IllegalArgumentException("После редактирования возникло противоречивое повторное обозначение");
            }
            return created;
        }
        if (!directory.itemsByKey.getOrDefault(key, List.of()).isEmpty()) {
            throw new IllegalArgumentException("Изделие с таким обозначением уже существует или находится в архиве");
        }
        var value = new CatalogItem();
        value.setDesignation(designation);
        value.setName(name);
        value.setMeasurementUnit(units.findById(unit.id()));
        var saved = catalog.create(value);
        var option = new ItemOption(saved.getId(), saved.getDesignation(), saved.getName(), unit.id(), unit.name(), null, false);
        directory.add(option);
        createdInRun.put(key, option);
        result.createdItems++;
        result.changes.add(new JournalChange("ITEM_CREATED", option.id(), null, itemLabel(option)));
        return option;
    }

    private void resolveSuppliers(Group group, Decision decision, Snapshot directory, ItemOption item, Counters result) {
        List<SupplierDecision> suppliers = decision.suppliers() == null ? List.of() : decision.suppliers();
        if (suppliers.size() > 50) {
            throw new IllegalArgumentException("Слишком много поставщиков одного изделия");
        }
        Map<String, SupplierProposal> proposals = new HashMap<>();
        for (var proposal : group.suppliers()) {
            proposals.put(norm(proposal.sourceName()), proposal);
        }
        Set<String> processed = new HashSet<>();
        Set<String> aliasKeys = new HashSet<>();
        for (var supplier : suppliers) {
            if (supplier == null) {
                throw new IllegalArgumentException("Некорректное сопоставление поставщика");
            }
            String sourceKey = norm(supplier.sourceName());
            var proposal = proposals.get(sourceKey);
            if (!sourceKey.isBlank() && proposal == null) {
                throw new IllegalArgumentException("Поставщик не соответствует исходной строке");
            }
            processed.add(sourceKey);
            if (SKIP.equals(supplier.action())) {
                continue;
            }
            OrganizationOption organization = resolveOrganization(supplier, decision.confirmed(), directory, result);
            if (supplier.rememberAlias()) {
                if (proposal == null || CatalogImportExcel.suppliers(proposal.sourceName()).ambiguous()) {
                    throw new IllegalArgumentException("Не сохраняйте составную ячейку как одно альтернативное наименование");
                }
                if (!aliasKeys.add(sourceKey) || suppliers.stream().filter(s -> s != null && !SKIP.equals(s.action())
                        && norm(s.sourceName()).equals(sourceKey)).count() != 1) {
                    throw new IllegalArgumentException("Для одного альтернативного названия выберите одну организацию");
                }
                saveAlias(proposal.sourceName(), organization, directory, result);
            }
            var link = new Link(item.id(), organization.id());
            if (directory.links.add(link)) {
                var value = new ItemSupplier();
                value.setSupplier(organizations.findById(organization.id()));
                links.create(item.id(), value);
                result.addedLinks++;
                result.changes.add(new JournalChange("LINK_ADDED", item.id(), organization.id(),
                        itemLabel(item) + " · " + organization.name()));
            }
        }
        if (!processed.containsAll(proposals.keySet())) {
            throw new IllegalArgumentException("Разрешите или исключите все исходные варианты поставщиков");
        }
    }

    private OrganizationOption resolveOrganization(SupplierDecision decision, boolean confirmed, Snapshot directory, Counters result) {
        if (USE_EXISTING.equals(decision.action())) {
            var chosen = directory.organizations.get(decision.organizationId());
            if (chosen == null || chosen.archived()) {
                throw new IllegalArgumentException("Выберите действующую организацию");
            }
            if (!chosen.supplier()) {
                if (!confirmed) {
                    throw new IllegalArgumentException("Подтвердите добавление роли поставщика");
                }
                var existing = organizations.findById(chosen.id());
                var values = new Organization();
                values.setName(existing.getName());
                values.setShortName(existing.getShortName());
                values.setInn(existing.getInn());
                values.setNotes(existing.getNotes());
                var roles = new HashSet<>(existing.getRoles());
                roles.add(OrganizationRole.SUPPLIER);
                values.setRoles(roles);
                organizations.update(chosen.id(), values);
                chosen = new OrganizationOption(chosen.id(), chosen.name(), chosen.shortName(), true, false);
                directory.replace(chosen);
                result.addedSupplierRoles++;
                result.changes.add(new JournalChange("ROLE_ADDED", null, chosen.id(), chosen.name()));
            }
            return chosen;
        }
        if (!CREATE.equals(decision.action())) {
            throw new IllegalArgumentException("Выберите создание, сопоставление или пропуск поставщика");
        }
        String name = clean(decision.name(), 255, true);
        var parts = CatalogImportExcel.suppliers(name);
        if (parts.ambiguous() || parts.names().size() != 1) {
            throw new IllegalArgumentException("Разделите поставщиков или выберите существующую организацию");
        }
        var matches = directory.organizationMatches(name);
        Long alias = directory.aliases.get(norm(name));
        if (matches.size() == 1 && result.createdOrganizationIds.contains(matches.getFirst().id())
                && (alias == null || alias.equals(matches.getFirst().id()))) {
            return matches.getFirst();
        }
        if (!matches.isEmpty() || alias != null) {
            throw new IllegalArgumentException("Организация «" + name + "» уже существует; сопоставьте её вместо создания");
        }
        var value = new Organization();
        value.setName(name);
        value.getRoles().add(OrganizationRole.SUPPLIER);
        var saved = organizations.create(value);
        var chosen = new OrganizationOption(saved.getId(), saved.getName(), saved.getShortName(), true, false);
        result.createdOrganizations++;
        result.createdOrganizationIds.add(chosen.id());
        directory.add(chosen);
        result.changes.add(new JournalChange("ORGANIZATION_CREATED", null, chosen.id(), chosen.name()));
        return chosen;
    }

    private void saveAlias(String source, OrganizationOption target, Snapshot directory, Counters result) {
        String alias = clean(source, 255, true);
        String key = norm(alias);
        Long prior = directory.aliases.get(key);
        if (prior != null) {
            if (!prior.equals(target.id())) {
                throw new IllegalArgumentException("Альтернативное название уже связано с другой организацией: " + alias);
            }
            return;
        }
        var matches = directory.organizationMatches(alias);
        if (matches.size() == 1) {
            if (matches.getFirst().id().equals(target.id())) {
                return;
            }
            throw new IllegalArgumentException("Альтернативное название совпадает с другой организацией: " + alias);
        }
        db.update("insert into catalog_import_supplier_aliases(alias_key,alias_name,organization_id) values(?,?,?)",
                key, alias, target.id());
        directory.aliases.put(key, target.id());
        result.savedAliases++;
        result.changes.add(new JournalChange("ALIAS_SAVED", null, target.id(), alias + " → " + target.name()));
    }

    public Mapping rememberedMapping(String signature) {
        var actor = requireAdmin();
        checkSignature(signature);
        return db.query("""
                select header_row,designation_col,name_col,quantity_col,supplier_col
                from catalog_import_mappings where actor_id=? and signature=?
                """, (rs, row) -> new Mapping(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getObject(4, Integer.class),
                rs.getObject(5, Integer.class)), actor.id(), signature).stream().findFirst().orElse(null);
    }

    private void saveMapping(long actor, String signature, Mapping mapping) {
        checkSignature(signature);
        if (mapping == null || mapping.headerRow() < 0 || mapping.headerRow() > CatalogImportExcel.MAX_ROWS
                || mapping.designation() < 1 || mapping.designation() > CatalogImportExcel.MAX_COLUMNS || mapping.name() < 1
                || mapping.name() > CatalogImportExcel.MAX_COLUMNS) {
            throw new IllegalArgumentException("Некорректное сопоставление столбцов");
        }
        Set<Integer> selected = new HashSet<>();
        for (Integer column : java.util.Arrays.asList(mapping.designation(), mapping.name(), mapping.quantity(), mapping.supplier())) {
            if (column != null && (column < 1 || column > CatalogImportExcel.MAX_COLUMNS || !selected.add(column))) {
                throw new IllegalArgumentException("Для столбцов импорта выберите различные номера");
            }
        }
        db.update("delete from catalog_import_mappings where actor_id=? and signature=?", actor, signature);
        db.update("""
                insert into catalog_import_mappings(actor_id,signature,header_row,designation_col,name_col,quantity_col,supplier_col)
                values(?,?,?,?,?,?,?)
                """, actor, signature, mapping.headerRow(), mapping.designation(), mapping.name(), mapping.quantity(), mapping.supplier());
    }

    private static void checkSignature(String signature) {
        if (signature == null || !signature.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("Некорректная сигнатура столбцов");
        }
    }

    public List<Result> history() {
        requireAdmin();
        return db.queryForList("select id from catalog_import_runs order by id desc limit 50", Long.class)
                .stream().map(id -> readRun(id, false)).toList();
    }

    public Result historyEntry(long id) {
        requireAdmin();
        return readRun(id, true);
    }

    private Result readRun(long id, boolean detail) {
        List<String> files = db.queryForList("select file_name from catalog_import_files where run_id=? order by ordinal",
                String.class, id);
        List<JournalChange> changes = detail
                ? db.query("""
                        select operation,catalog_item_id,organization_id,label from catalog_import_changes
                        where run_id=? order by ordinal
                        """, (rs, row) -> new JournalChange(rs.getString(1), rs.getObject(2, Long.class), rs.getObject(3, Long.class),
                        rs.getString(4)), id)
                : List.of();
        return db.query("""
                select created_items,existing_items,created_organizations,added_supplier_roles,added_links,saved_aliases,
                  skipped,source_rows,occurred_at,actor_name from catalog_import_runs where id=?
                """, (rs, row) -> new Result(id, rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5),
                rs.getInt(6), rs.getInt(7), rs.getInt(8), files, rs.getObject(9, OffsetDateTime.class), rs.getString(10),
                changes), id).stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Запись импорта не найдена"));
    }

    private Result journal(CurrentUserService.Actor actor, Counters counters, int sourceRows, List<String> files) {
        var key = new GeneratedKeyHolder();
        db.update(con -> {
            var statement = con.prepareStatement("""
                    insert into catalog_import_runs(actor_id,actor_name,source_rows,created_items,existing_items,
                      created_organizations,added_supplier_roles,added_links,saved_aliases,skipped,result)
                    values(?,?,?,?,?,?,?,?,?,?,'SUCCESS')
                    """, new String[]{"id"});
            statement.setLong(1, actor.id());
            statement.setString(2, actor.fullName());
            statement.setInt(3, sourceRows);
            statement.setInt(4, counters.createdItems);
            statement.setInt(5, counters.existingItems);
            statement.setInt(6, counters.createdOrganizations);
            statement.setInt(7, counters.addedSupplierRoles);
            statement.setInt(8, counters.addedLinks);
            statement.setInt(9, counters.savedAliases);
            statement.setInt(10, counters.skipped);
            return statement;
        }, key);
        long id = Objects.requireNonNull(key.getKey()).longValue();
        for (int i = 0; i < files.size(); i++) {
            db.update("insert into catalog_import_files(run_id,ordinal,file_name) values(?,?,?)", id, i, files.get(i));
        }
        for (int i = 0; i < counters.changes.size(); i++) {
            var change = counters.changes.get(i);
            db.update("""
                    insert into catalog_import_changes(run_id,ordinal,operation,catalog_item_id,organization_id,label)
                    values(?,?,?,?,?,?)
                    """, id, i, change.type(), change.itemId(), change.organizationId(), change.label());
        }
        return readRun(id, true);
    }

    private void lockDirectory() {
        db.queryForList("select id from catalog_import_mutex where id=1 for update", Integer.class);
        boolean postgres = Boolean.TRUE.equals(db.execute(
                (ConnectionCallback<Boolean>) connection -> "PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())));
        if (postgres) {
            db.execute("""
                    lock table catalog_items, organizations, organization_roles, measurement_units, item_suppliers,
                      catalog_import_supplier_aliases in share row exclusive mode
                    """);
        }
    }

    private Snapshot snapshot() {
        var itemOptions = db.query("""
                select i.id,i.designation,i.name,u.id,u.name,coalesce(nullif(o.short_name,''),o.name,i.manufacturer),i.archived_at
                from catalog_items i join measurement_units u on u.id=i.measurement_unit_id
                left join organizations o on o.id=i.manufacturer_id order by i.id
                """, (rs, row) -> new ItemOption(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getString(6), rs.getObject(7) != null));
        var organizationOptions = db.query("""
                select o.id,o.name,o.short_name,exists(select 1 from organization_roles r
                  where r.organization_id=o.id and r.role='SUPPLIER'),o.archived_at
                from organizations o order by o.id
                """, (rs, row) -> new OrganizationOption(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                rs.getObject(5) != null));
        var unitOptions = db.query("select id,name,active from measurement_units order by id",
                (rs, row) -> new UnitOption(rs.getLong(1), rs.getString(2), rs.getBoolean(3)));
        Map<String, Long> aliases = new LinkedHashMap<>();
        db.query("select alias_key,organization_id from catalog_import_supplier_aliases order by alias_key",
                rs -> {
                    aliases.put(rs.getString(1), rs.getLong(2));
                });
        var existingLinks = db.query("select catalog_item_id,supplier_id from item_suppliers order by catalog_item_id,supplier_id",
                (rs, row) -> new Link(rs.getLong(1), rs.getLong(2)));
        return new Snapshot(itemOptions, organizationOptions, unitOptions, aliases, existingLinks);
    }

    private static class Snapshot {

        private final Map<Long, ItemOption> items = new LinkedHashMap<>();
        private final Map<String, List<ItemOption>> itemsByKey = new HashMap<>();
        private final Map<Long, OrganizationOption> organizations = new LinkedHashMap<>();
        private final Map<String, Set<Long>> organizationsByName = new HashMap<>();
        private final Map<Long, UnitOption> units = new LinkedHashMap<>();
        private final Map<String, Long> aliases;
        private final Set<Link> links;
        private final String version;

        Snapshot(
                List<ItemOption> itemOptions,
                List<OrganizationOption> organizationOptions,
                List<UnitOption> unitOptions,
                Map<String, Long> aliases,
                List<Link> links) {
            itemOptions.forEach(this::add);
            organizationOptions.forEach(this::add);
            unitOptions.forEach(unit -> units.put(unit.id(), unit));
            this.aliases = aliases;
            this.links = new HashSet<>(links);
            this.version = digest(itemOptions, organizationOptions, unitOptions, aliases, links);
        }

        void add(ItemOption item) {
            items.put(item.id(), item);
            itemsByKey.computeIfAbsent(itemKey(item.designation(), item.name()), ignored -> new ArrayList<>()).add(item);
        }

        void add(OrganizationOption organization) {
            organizations.put(organization.id(), organization);
            for (String name : List.of(norm(organization.name()), norm(organization.shortName()))) {
                if (!name.isBlank()) {
                    organizationsByName.computeIfAbsent(name, ignored -> new LinkedHashSet<>()).add(organization.id());
                }
            }
        }

        void replace(OrganizationOption organization) {
            organizations.put(organization.id(), organization);
        }

        List<OrganizationOption> organizationMatches(String name) {
            return organizationsByName.getOrDefault(norm(name), Set.of()).stream()
                    .map(organizations::get).sorted(Comparator.comparing(OrganizationOption::id)).toList();
        }

        String unitName(String name) {
            var unit = unit(name);
            return unit == null ? null : unit.name();
        }

        UnitOption unit(String name) {
            return units.values().stream().filter(unit -> unit.active() && norm(unit.name()).equals(norm(name))).findFirst().orElse(null);
        }
    }

    private static class Counters {

        private int createdItems;
        private int existingItems;
        private int createdOrganizations;
        private int addedSupplierRoles;
        private int addedLinks;
        private int savedAliases;
        private int skipped;
        private final Set<Long> createdOrganizationIds = new HashSet<>();
        private final List<JournalChange> changes = new ArrayList<>();
    }

    /** Normalization is for searching, not rewriting the source fields. */
    private static String norm(String value) {
        return CatalogImportExcel.normalize(Objects.requireNonNullElse(value, ""));
    }

    private static boolean explicitlyPieces(String quantity) {
        return norm(quantity).matches("[+-]?\\d+(?:[.,]\\d+)?\\s*шт\\.?");
    }

    private static String itemKey(String designation, String name) {
        String key = norm(designation);
        return key.isBlank() ? "N:" + norm(name) : "D:" + key;
    }

    private static String clean(String value, int max, boolean required) {
        String result = Objects.requireNonNullElse(value, "").strip();
        if (required && result.isBlank()) {
            throw new IllegalArgumentException("Укажите наименование");
        }
        if (result.length() > max || result.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Некорректный текст (максимум " + max + " символов)");
        }
        return result;
    }

    private static String itemLabel(ItemOption item) {
        return Objects.requireNonNullElse(item.designation(), "") + " " + item.name();
    }

    private static boolean similar(String left, String right) {
        String a = norm(left);
        String b = norm(right);
        if (a.equals(b) || a.length() < 4 || b.length() < 4 || Math.abs(a.length() - b.length()) > 1) {
            return false;
        }
        if (a.length() > b.length()) {
            String swap = a;
            a = b;
            b = swap;
        }
        int i = 0;
        int j = 0;
        int differences = 0;
        while (i < a.length() && j < b.length()) {
            if (a.charAt(i) == b.charAt(j)) {
                i++;
                j++;
            } else if (++differences > 1) {
                return false;
            } else {
                if (a.length() == b.length()) {
                    i++;
                }
                j++;
            }
        }
        return differences + b.length() - j <= 1;
    }

    private static String digest(
            Collection<ItemOption> items,
            Collection<OrganizationOption> organizations,
            Collection<UnitOption> units,
            Map<String, Long> aliases,
            Collection<Link> links) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (var item : items) {
                hash(digest, item.id(), item.designation(), item.name(), item.unitId(), item.unit(), item.manufacturer(),
                        item.archived());
            }
            hash(digest, "|organizations");
            for (var org : organizations) {
                hash(digest, org.id(), org.name(), org.shortName(), org.supplier(), org.archived());
            }
            hash(digest, "|units");
            for (var unit : units) {
                hash(digest, unit.id(), unit.name(), unit.active());
            }
            hash(digest, "|aliases");
            aliases.forEach((alias, id) -> hash(digest, alias, id));
            hash(digest, "|links");
            links.forEach(link -> hash(digest, link.item(), link.organization()));
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void hash(MessageDigest digest, Object... values) {
        for (Object value : values) {
            String text = Objects.toString(value, "");
            digest.update((text.length() + ":").getBytes(StandardCharsets.UTF_8));
            digest.update(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
