package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.service.CatalogImportExcel.Mapping;
import ru.yurch.engflow.service.CatalogImportExcel.SourceRow;
import ru.yurch.engflow.service.CatalogImportService.Decision;
import ru.yurch.engflow.service.CatalogImportService.Group;
import ru.yurch.engflow.service.CatalogImportService.Preview;
import ru.yurch.engflow.service.CatalogImportService.SupplierDecision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@WithMockUser(username = "test-admin", roles = "ADMIN")
@TestPropertySource(
        properties = "spring.datasource.url=jdbc:h2:mem:catalog_import;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class CatalogImportServiceTest {

    @Autowired
    CatalogImportService imports;
    @Autowired
    OrganizationService organizations;
    @Autowired
    JdbcTemplate db;
    @Autowired
    MeasurementUnitService units;
    private String prefix;

    @BeforeEach
    void setup() {
        prefix = UUID.randomUUID().toString().substring(0, 7);
    }

    private SourceRow row(String file, int number, String designation, String name, String qty, String supplier) {
        return new SourceRow(file, number, prefix + designation, name, qty, supplier);
    }

    private Decision auto(Group g, boolean confirmed) {
        var supplierDecisions = g.suppliers().stream().map(p -> new SupplierDecision(
                p.sourceName(), p.name(), p.action(), p.organizationId(), false)).toList();
        return new Decision(g.key(), true, g.existingId() == null ? "CREATE" : "USE_EXISTING",
                g.existingId(), g.designation(), g.name(), g.unitId(), supplierDecisions, confirmed);
    }

    private List<Decision> decisions(Preview p) {
        return p.groups().stream().map(g -> auto(g, true)).toList();
    }

    @Test
    void importReflectsDirectoryChangesImmediatelyAndRetainsHistoricalInactiveUnit() {
        var custom = units.save(null, prefix + "я", "Кассета", new BigDecimal("0.25"), true);
        var rows = List.of(row("s.xlsx", 2, "unit", "Трубка, бухта 20 м", "0,25", ""));
        var preview = imports.preview(rows);
        assertThat(preview.units()).extracting(CatalogImportService.UnitOption::id).contains(custom.getId());
        var group = preview.groups().getFirst();
        assertThat(group.unit()).isEqualTo("уп.");
        assertThat(group.review()).isTrue();
        var decision = new Decision(group.key(), true, "CREATE", null, group.designation(), group.name(), custom.getId(), List.of(), true);
        imports.commit(rows, List.of(decision), preview.files(), Map.of(), preview.version());
        units.save(custom.getId(), custom.getName(), custom.getFullName(), custom.getQuantityStep(), false);
        var again = imports.preview(rows);
        assertThat(again.units()).extracting(CatalogImportService.UnitOption::id).doesNotContain(custom.getId());
        assertThat(again.groups().getFirst().unitId()).isEqualTo(custom.getId());
        assertThat(imports.commit(rows, decisions(again), again.files(), Map.of(), again.version()).createdItems()).isZero();

        var other = List.of(row("s.xlsx", 4, "other", "Другое изделие", "", ""));
        var changed = imports.preview(other);
        var g = changed.groups().getFirst();
        var forged = new Decision(g.key(), true, "CREATE", null, g.designation(), g.name(), custom.getId(), List.of(), true);
        assertThatThrownBy(() -> imports.commit(other, List.of(forged), changed.files(), Map.of(), changed.version()))
                .hasMessageContaining("действующую единицу");
    }

    private long count(String table) {
        return db.queryForObject("select count(*) from " + table, Long.class);
    }

    @Test
    void previewGroupsAcrossFilesAndRepeatedImportCreatesOnlyNewRecordsOnce() {
        var rows = List.of(row("first.xlsx", 2, "A", "Деталь", "1", prefix + "-А"),
                row("second.xlsx", 7, "a", "Деталь", "2", prefix + "-Б"),
                row("second.xlsx", 8, "B", "Без поставщика", "", ""));
        long baselineProducts = count("catalog_items");
        long baselineOrganizations = count("organizations");
        long baselineHistory = count("catalog_import_runs");
        long baselineDocuments = count("supplier_invoices") + count("projects") + count("procurements") + count("contracts");
        var p = imports.preview(rows);
        assertThat(p.sourceCount()).isEqualTo(3);
        assertThat(p.groups()).hasSize(2);
        assertThat(p.groups().getFirst().sources()).hasSize(2);
        assertThat(p.groups().getFirst().suppliers()).hasSize(2);
        assertThat(count("catalog_items")).isEqualTo(baselineProducts);
        assertThat(count("organizations")).isEqualTo(baselineOrganizations);
        assertThat(count("catalog_import_runs")).isEqualTo(baselineHistory);
        var signature = "a".repeat(64);
        var mapping = new Mapping(1, 2, 3, 4, 5);
        var result = imports.commit(rows, decisions(p), p.files(), Map.of(signature, mapping), p.version());
        assertThat(result.createdItems()).isEqualTo(2);
        assertThat(result.createdOrganizations()).isEqualTo(2);
        assertThat(result.addedLinks()).isEqualTo(2);
        assertThat(result.changes()).hasSize(6);
        assertThat(imports.rememberedMapping(signature)).isEqualTo(mapping);
        assertThat(imports.historyEntry(result.id()).files()).containsExactly("first.xlsx", "second.xlsx");
        assertThat(imports.historyEntry(result.id()).changes()).isEqualTo(result.changes());
        assertThat(db.queryForObject("select count(*) from catalog_items where designation like ? and manufacturer_id is not null",
                Long.class, prefix + "%")).isZero();
        var again = imports.preview(rows);
        var repeat = imports.commit(rows, decisions(again), again.files(), Map.of(), again.version());
        assertThat(repeat.createdItems()).isZero();
        assertThat(repeat.createdOrganizations()).isZero();
        assertThat(repeat.addedLinks()).isZero();
        assertThat(repeat.existingItems()).isEqualTo(2);
        assertThat(count("catalog_import_runs")).isEqualTo(baselineHistory + 2);
        assertThat(count("supplier_invoices") + count("projects") + count("procurements") + count("contracts"))
                .isEqualTo(baselineDocuments);
    }

    @Test
    void conflictRequiresConfirmationAndExistingItemNameAndUnitDoNotChange() {
        var rows = List.of(row("a.xlsx", 2, "A", "Трубка", "3 м", ""));
        var p = imports.preview(rows);
        assertThat(p.groups().getFirst().review()).isTrue();
        assertThatThrownBy(() -> imports.commit(rows, List.of(auto(p.groups().getFirst(), false)), p.files(), Map.of(), p.version()))
                .hasMessageContaining("спорной позиции");
        imports.commit(rows, decisions(p), p.files(), Map.of(), p.version());
        var changed = List.of(row("b.xlsx", 4, "A", "Другая деталь", "2 шт.", prefix + "Supplier"));
        var edited = imports.preview(changed);
        Group g = edited.groups().getFirst();
        assertThat(g.review()).isTrue();
        assertThat(g.existingId()).isNotNull();
        assertThat(g.unit()).isEqualTo("м");
        assertThatThrownBy(() -> imports.commit(changed, List.of(auto(g, false)), edited.files(), Map.of(), edited.version()))
                .hasMessageContaining("спорной позиции");
        var r = imports.commit(changed, decisions(edited), edited.files(), Map.of(), edited.version());
        assertThat(r.createdItems()).isZero();
        assertThat(r.addedLinks()).isEqualTo(1);
        assertThat(db.queryForObject("select name from catalog_items where id=?", String.class, g.existingId())).isEqualTo("Трубка");
    }

    @Test
    void confirmedAliasAndRoleAdditionRetainOrganizationAndItsExistingRoles() {
        var org = new Organization();
        org.setName(prefix + "Original");
        org.getRoles().add(OrganizationRole.CUSTOMER);
        org = organizations.create(org);
        long id = org.getId();
        var rows = List.of(row("a.xlsx", 3, "A", "Изделие", "1", prefix + "Alias"));
        var p = imports.preview(rows);
        var g = p.groups().getFirst();
        assertThat(db.queryForObject("select count(*) from catalog_import_supplier_aliases where alias_key=?",
                Long.class, CatalogImportExcel.normalize(prefix + "Alias"))).isZero();
        var d = new Decision(g.key(), true, "CREATE", null, g.designation(), g.name(), g.unitId(),
                List.of(new SupplierDecision(g.suppliers().getFirst().sourceName(), prefix + "Alias", "USE_EXISTING", id, true)),
                true);
        var r = imports.commit(rows, List.of(d), p.files(), Map.of(), p.version());
        assertThat(r.createdOrganizations()).isZero();
        assertThat(r.addedSupplierRoles()).isEqualTo(1);
        assertThat(r.savedAliases()).isEqualTo(1);
        assertThat(organizations.findById(id).getRoles()).contains(OrganizationRole.CUSTOMER, OrganizationRole.SUPPLIER);
        var mapped = imports.preview(rows).groups().getFirst().suppliers().getFirst();
        assertThat(mapped.action()).isEqualTo("USE_EXISTING");
        assertThat(mapped.organizationId()).isEqualTo(id);
    }

    @Test
    void stalePreviewAndPartialFailureAreRejectedAndAllWritesRollback() {
        var rows = List.of(row("a.xlsx", 2, "A", "Деталь", "1", prefix + "Supplier"),
                row("b.xlsx", 2, "B", "Вторая деталь", "2", ""));
        var old = imports.preview(rows);
        var other = new Organization();
        other.setName(prefix + "-other");
        other.getRoles().add(OrganizationRole.CUSTOMER);
        organizations.create(other);
        assertThatThrownBy(() -> imports.commit(rows, decisions(old), old.files(), Map.of(), old.version()))
                .hasMessageContaining("изменились");
        var p = imports.preview(rows);
        var broken = new ArrayList<>(decisions(p));
        Group second = p.groups().getLast();
        broken.set(1, new Decision(second.key(), true, "CREATE", null, second.designation(), "", second.unitId(),
                List.of(), true));
        long items = count("catalog_items");
        long orgs = count("organizations");
        long history = count("catalog_import_runs");
        long links = count("item_suppliers");
        assertThatThrownBy(() -> imports.commit(rows, broken, p.files(), Map.of(), p.version())).hasMessageContaining("наименование");
        assertThat(count("catalog_items")).isEqualTo(items);
        assertThat(count("organizations")).isEqualTo(orgs);
        assertThat(count("catalog_import_runs")).isEqualTo(history);
        assertThat(count("item_suppliers")).isEqualTo(links);
    }

    @Test
    void archivedItemAndSupplierRemainBlockedAndSimilarCodesAreOnlySuggestions() {
        var rows = List.of(row("a.xlsx", 2, "ABC", "A", "1", prefix + "Supplier"));
        var p = imports.preview(rows);
        var r = imports.commit(rows, decisions(p), p.files(), Map.of(), p.version());
        Long item = r.changes().stream().filter(c -> c.type().equals("ITEM_CREATED")).findFirst().orElseThrow().itemId();
        Long org = r.changes().stream().filter(c -> c.type().equals("ORGANIZATION_CREATED")).findFirst().orElseThrow().organizationId();
        db.update("update catalog_items set archived_at=current_timestamp where id=?", item);
        db.update("update organizations set archived_at=current_timestamp where id=?", org);
        var archived = imports.preview(rows);
        assertThat(archived.groups().getFirst().review()).isTrue();
        assertThat(archived.groups().getFirst().existingId()).isNull();
        assertThatThrownBy(() -> imports.commit(rows, decisions(archived), archived.files(), Map.of(), archived.version()))
                .hasMessageContaining("архиве");
        var otherRows = List.of(row("a.xlsx", 2, "ABD", "A", "1", ""));
        Group similar = imports.preview(otherRows).groups().getFirst();
        assertThat(similar.existingId()).isNull();
        assertThat(similar.candidates()).anyMatch(candidate -> candidate.id().equals(item));
    }

    @Test
    @WithMockUser(username = "test-user", roles = "USER")
    void nonAdminCannotPreviewCommitOrReadPreferencesAndJournal() {
        var rows = List.of(row("a.xlsx", 2, "A", "Деталь", "1", ""));
        assertThatThrownBy(() -> units.save(null, "уд.", "Единица", BigDecimal.ONE, true)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> units.delete(1L)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> imports.preview(rows)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> imports.commit(rows, List.of(), List.of("a.xlsx"), Map.of(), "ignored"))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> imports.rememberedMapping("a".repeat(64))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(imports::history).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> imports.historyEntry(1)).isInstanceOf(AccessDeniedException.class);
    }
}
