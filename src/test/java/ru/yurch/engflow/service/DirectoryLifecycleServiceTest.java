package ru.yurch.engflow.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.Contact;
import ru.yurch.engflow.model.ItemSupplier;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.repository.MeasurementUnitRepository;
import ru.yurch.engflow.service.DirectoryLifecycleService.Directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@org.springframework.security.test.context.support.WithMockUser(username = "test-admin", roles = "ADMIN")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@TestPropertySource(
        properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_lifecycle;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
class DirectoryLifecycleServiceTest {

    @Autowired
    DirectoryLifecycleService lifecycle;
    @Autowired
    EntityManager entities;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MeasurementUnitRepository units;
    @Autowired
    CatalogItemService catalog;
    @Autowired
    CatalogItemAnalogService analogs;
    @Autowired
    OrganizationService organizations;
    @Autowired
    ProjectItemService configuration;
    @Autowired
    ProcurementService procurements;
    @Autowired
    SupplierInvoiceService invoices;
    @Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    @Test
    void supplierAliasFollowsMergeAndIsRemovedWhenOrganizationIsDeleted() {
        Organization primary = organization("Merge alias target");
        Organization old = organization("Merge alias source");
        entities.flush();
        jdbc.update("insert into catalog_import_supplier_aliases(alias_key,alias_name,organization_id) values(?,?,?)",
                "alias test", "Alias test", old.getId());
        var preview = lifecycle.preview(Directory.ORGANIZATIONS, List.of(old.getId()));
        assertThat(preview.getDeletable()).isOne();
        assertThat(preview.entries().getFirst().dependencies()).hasSize(1);
        lifecycle.merge(Directory.ORGANIZATIONS, List.of(primary.getId(), old.getId()), primary.getId(), Map.of());
        assertThat(jdbc.queryForObject("select organization_id from catalog_import_supplier_aliases where alias_key=?",
                Long.class, "alias test")).isEqualTo(primary.getId());
        assertThat(lifecycle.deleteAvailable(Directory.ORGANIZATIONS, List.of(primary.getId()))).isOne();
        assertThat(jdbc.queryForObject("select count(*) from catalog_import_supplier_aliases where alias_key=?",
                Long.class, "alias test")).isZero();
    }

    @Test
    void deletesReferenceLinksWithoutDeletingSuppliersOrOtherItemsAndRechecksBulkDependencies() {
        Organization supplier = organization("Supplier");
        CatalogItem unused = item("Unused");
        CatalogItem used = item("Used");
        link(unused, supplier, "A", "Reference");
        analogs.add(unused.getId(), used.getId());
        Project project = project("USED");
        configuration(project, used, "2");
        entities.flush();
        var ids = List.of(unused.getId(), used.getId());
        assertThat(lifecycle.preview(Directory.ITEMS, ids).getDeletable()).isEqualTo(1);
        assertThat(lifecycle.deleteAvailable(Directory.ITEMS, ids)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from catalog_items", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from catalog_item_analogs", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from item_suppliers", Long.class)).isZero();
        assertThat(organizations.findById(supplier.getId())).isNotNull();
        CatalogItem race = item("New dependency after preview");
        entities.flush();
        assertThat(lifecycle.preview(Directory.ITEMS, List.of(race.getId())).getDeletable()).isEqualTo(1);
        configuration(project, race, "1");
        entities.flush();
        assertThat(lifecycle.deleteAvailable(Directory.ITEMS, List.of(race.getId()))).isZero();
    }

    @Test
    void deletesOrganizationWithContactsAndReferenceSuppliersButBlocksManufacturer() {
        Organization disposable = organization("Disposable");
        CatalogItem item = item("Catalog");
        link(item, disposable, "A", "B");
        contact(disposable, "Contact");
        entities.flush();
        assertThat(lifecycle.preview(Directory.ORGANIZATIONS, List.of(disposable.getId())).entries().getFirst().dependencies())
                .hasSize(2);
        assertThat(lifecycle.deleteAvailable(Directory.ORGANIZATIONS, List.of(disposable.getId()))).isEqualTo(1);
        assertThat(catalog.findById(item.getId())).isNotNull();
        Organization maker = organization("Manufacturer");
        CatalogItem retained = entities.find(CatalogItem.class, item.getId());
        retained.setManufacturerOrganization(maker);
        entities.flush();
        assertThat(lifecycle.deleteAvailable(Directory.ORGANIZATIONS, List.of(maker.getId()))).isZero();
    }

    @Test
    void archivesHideNewChoicesAndPreserveHistoricalConfigurationAndExistingSelections() {
        Organization maker = organization("Archived maker");
        CatalogItem item = item("Archived item");
        item.setManufacturerOrganization(maker);
        Project project = project("HISTORY");
        ProjectItem row = configuration(project, item, "3");
        entities.flush();
        lifecycle.archive(Directory.ITEMS, List.of(item.getId()), true);
        lifecycle.archive(Directory.ORGANIZATIONS, List.of(maker.getId()), true);
        assertThat(catalog.findAll(null)).isEmpty();
        assertThat(catalog.autocomplete("Archived")).isEmpty();
        assertThat(organizations.findSuppliers()).isEmpty();
        assertThat(organizations.choices(null)).isEmpty();
        assertThat(organizations.choices(maker)).extracting(Organization::getId).containsExactly(maker.getId());
        assertThat(organizations.selectable(maker.getId(), maker)).isNotNull();
        assertThatThrownBy(() -> organizations.selectable(maker.getId(), null)).hasMessageContaining("архиве");
        assertThat(configuration.findByProject(project.getId())).singleElement()
                .satisfies(loaded -> assertThat(loaded.getRequiredQuantity()).isEqualByComparingTo("3"));
        ProjectItem values = new ProjectItem();
        values.setCatalogItem(catalog.findById(item.getId()));
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setQuantity(new BigDecimal("3"));
        values.getAllocations().add(allocation);
        configuration.update(project.getId(), row.getId(), values);
        Project other = project("NEW");
        assertThatThrownBy(() -> configuration.create(other.getId(), values)).hasMessageContaining("архиве");
        lifecycle.archive(Directory.ITEMS, List.of(item.getId()), false);
        lifecycle.archive(Directory.ORGANIZATIONS, List.of(maker.getId()), false);
        assertThat(catalog.findAll(null)).hasSize(1);
        assertThat(organizations.findSuppliers()).hasSize(1);
    }

    @Test
    void organizationMergeTransfersEveryReferenceAndPreservesSharedInvoiceAndStorageKeys() {
        Organization primary = organization("Primary");
        primary.getRoles().add(OrganizationRole.CUSTOMER);
        Organization source = organization("Source");
        source.getRoles().add(OrganizationRole.MANUFACTURER);
        CatalogItem catalogItem = item("Manufactured");
        catalogItem.setManufacturerOrganization(source);
        link(catalogItem, primary, "A", "Primary note");
        link(catalogItem, source, "A", "Source note");
        contact(primary, "Same contact");
        contact(source, "Same contact");
        contact(source, "Other contact");
        Project first = project("FIRST");
        first.setCustomer(source);
        Project second = project("SECOND");
        entities.flush();
        long firstOrder = insert("procurements", Map.of("project_id", first.getId(), "supplier_id", source.getId(), "sequence_number", 1,
                "created_at", Instant.now(), "updated_at", Instant.now()));
        long secondOrder = insert("procurements", Map.of("project_id", second.getId(), "supplier_id", source.getId(), "sequence_number", 1,
                "created_at", Instant.now(), "updated_at", Instant.now()));
        ProjectItem firstItem = configuration(first, catalogItem, "1");
        ProjectItem secondItem = configuration(second, catalogItem, "1");
        entities.flush();
        long firstLine = procurementLine(firstOrder, firstItem.getId());
        long secondLine = procurementLine(secondOrder, secondItem.getId());
        long invoice = insert("supplier_invoices", Map.of("supplier_id", source.getId(), "invoice_number", "SHARED",
                "invoice_date", LocalDate.now(), "currency_code", "RUB", "file_storage_name", "keep/invoice.pdf",
                "created_at", Instant.now(), "updated_at", Instant.now()));
        insert("supplier_invoice_lines", Map.of("supplier_invoice_id", invoice, "procurement_line_id", firstLine, "quantity", 1));
        insert("supplier_invoice_lines", Map.of("supplier_invoice_id", invoice, "procurement_line_id", secondLine, "quantity", 1));
        insert("transfer_acts", Map.of("project_id", first.getId(), "manufacturer_organization_id", source.getId(), "number", 1,
                "act_year", 2026, "act_date", LocalDate.now(), "delivered_date", LocalDate.now(), "received_date", LocalDate.now(),
                "delivered_by", "A", "received_by", "B", "created_at", Instant.now()));
        insert("material_transfers", Map.of("project_id", first.getId(), "recipient_organization_id", source.getId(),
                "transfer_date", LocalDate.now(), "created_at", Instant.now(), "updated_at", Instant.now(), "export_storage_key",
                "keep.xlsx"));
        insert("laser_cutting_orders", Map.of("project_id", first.getId(), "manufacturer_organization_id", source.getId(),
                "status", "DRAFT", "created_at", Instant.now(), "updated_at", Instant.now()));
        List<Long> selection = List.of(primary.getId(), source.getId());
        assertThat(lifecycle.mergePreview(Directory.ORGANIZATIONS, selection, primary.getId()).conflicts()).isEmpty();
        lifecycle.merge(Directory.ORGANIZATIONS, selection, primary.getId(), Map.of("name", source.getId().toString()));
        assertThat(organizations.findById(primary.getId()).getName()).isEqualTo("Source");
        assertThat(organizations.findById(primary.getId()).getRoles())
                .contains(OrganizationRole.CUSTOMER, OrganizationRole.SUPPLIER, OrganizationRole.MANUFACTURER);
        assertThat(jdbc.queryForObject("select count(*) from contacts", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from item_suppliers", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select notes from item_suppliers", String.class)).contains("Primary note", "Source note");
        assertThat(jdbc.queryForObject("select file_storage_name from supplier_invoices where id=?", String.class, invoice))
                .isEqualTo("keep/invoice.pdf");
        assertThat(jdbc.queryForObject("select count(*) from supplier_invoice_lines where supplier_invoice_id=?", Long.class, invoice))
                .isEqualTo(2);
        for (String reference : List.of("projects.customer_id", "catalog_items.manufacturer_id", "procurements.supplier_id",
                "supplier_invoices.supplier_id", "transfer_acts.manufacturer_organization_id",
                "material_transfers.recipient_organization_id",
                "laser_cutting_orders.manufacturer_organization_id")) {
            String[] parts = reference.split("\\.");
            assertThat(jdbc.queryForObject("select count(*) from " + parts[0] + " where " + parts[1] + "=?", Long.class, source.getId()))
                    .isZero();
        }
    }

    @Test
    void conflictsBlockOrganizationMergeWithoutChangingReferences() {
        Organization primary = organization("Primary");
        Organization source = organization("Source");
        CatalogItem item = item("Item");
        link(item, primary, "A", "First");
        link(item, source, "B", "Second");
        entities.flush();
        List<Long> ids = List.of(primary.getId(), source.getId());
        assertThat(lifecycle.mergePreview(Directory.ORGANIZATIONS, ids, primary.getId()).conflicts()).isNotEmpty();
        assertThatThrownBy(() -> lifecycle.merge(Directory.ORGANIZATIONS, ids, primary.getId(), Map.of()))
                .hasMessageContaining("артикулы");
        assertThat(jdbc.queryForObject("select count(*) from organizations", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from item_suppliers", Long.class)).isEqualTo(2);
    }

    @Test
    void duplicateDocumentNumbersAreBlockedWithoutRenumbering() {
        Organization first = organization("First supplier");
        Organization second = organization("Second supplier");
        Project project = project("NUMBER-CONFLICT");
        entities.flush();
        for (Organization supplier : List.of(first, second)) {
            insert("procurements", Map.of("project_id", project.getId(), "supplier_id", supplier.getId(), "sequence_number", 1,
                    "created_at", Instant.now(), "updated_at", Instant.now()));
            insert("supplier_invoices", Map.of("supplier_id", supplier.getId(), "invoice_number", "SAME",
                    "invoice_date", LocalDate.now(), "currency_code", "RUB", "created_at", Instant.now(), "updated_at", Instant.now()));
        }
        var ids = List.of(first.getId(), second.getId());
        assertThat(lifecycle.mergePreview(Directory.ORGANIZATIONS, ids, first.getId()).conflicts())
                .anyMatch(message -> message.contains("номера закупок")).anyMatch(message -> message.contains("номера счетов"));
        assertThatThrownBy(() -> lifecycle.merge(Directory.ORGANIZATIONS, ids, first.getId(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("select count(*) from procurements where sequence_number=1", Long.class)).isEqualTo(2);
    }

    @Test
    void archivedSupplierCanCompleteExistingProcurementButCannotBeChosenForNewOne() {
        Organization supplier = organization("Existing supplier");
        Project project = project("COMPLETE-ARCHIVED");
        entities.flush();
        var order = new ru.yurch.engflow.model.Procurement();
        order.setSupplier(supplier);
        order = procurements.create(project.getId(), order);
        lifecycle.archive(Directory.ORGANIZATIONS, List.of(supplier.getId()), true);
        procurements.markRfqSent(project.getId(), order.getId());
        var values = new ru.yurch.engflow.model.Procurement();
        values.setSupplier(organizations.findById(supplier.getId()));
        values.setNotes("Continued");
        procurements.update(project.getId(), order.getId(), values);
        var invoice = new ru.yurch.engflow.model.SupplierInvoice();
        invoice.setInvoiceDate(LocalDate.now());
        invoice.setInvoiceNumber("AFTER-ARCHIVE");
        assertThat(invoices.create(project.getId(), order.getId(), invoice, null).getId()).isNotNull();
        assertThat(procurements.find(project.getId(), order.getId()).getNotes()).isEqualTo("Continued");
        assertThatThrownBy(() -> procurements.create(project.getId(), values)).hasMessageContaining("архиве");
    }

    @Test
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void lateForeignKeyFailureRollsBackTransferredLinksAndChangedProperties() {
        jdbc.execute("create table lifecycle_test_reference(id bigint primary key,organization_id bigint references organizations(id))");
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
        long[] ids = transaction.execute(status -> {
            Organization first = organization("Rollback primary");
            Organization second = organization("Rollback source");
            CatalogItem item = item("Rollback item");
            link(item, second, "A", "Preserve");
            entities.flush();
            return new long[]{first.getId(), second.getId(), item.getId()};
        });
        try {
            jdbc.update("insert into lifecycle_test_reference values (1,?)", ids[1]);
            assertThatThrownBy(() -> lifecycle.merge(Directory.ORGANIZATIONS, List.of(ids[0], ids[1]), ids[0],
                    Map.of("name", Long.toString(ids[1])))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("select name from organizations where id=?", String.class, ids[0]))
                    .isEqualTo("Rollback primary");
            assertThat(jdbc.queryForObject("select supplier_id from item_suppliers where catalog_item_id=?", Long.class, ids[2]))
                    .isEqualTo(ids[1]);
            assertThat(jdbc.queryForObject("select count(*) from organizations where id in (?,?)", Long.class, ids[0], ids[1]))
                    .isEqualTo(2);
        } finally {
            jdbc.execute("drop table lifecycle_test_reference");
            lifecycle.deleteAvailable(Directory.ORGANIZATIONS, List.of(ids[0], ids[1]));
            lifecycle.deleteAvailable(Directory.ITEMS, List.of(ids[2]));
        }
    }

    @Test
    void catalogMergeReusesConfigurationMergeAndPreservesSupplierNotesAndAnalogSymmetry() {
        CatalogItem primary = item("Primary");
        CatalogItem source = item("Source");
        CatalogItem analog = item("Analog");
        Organization supplier = organization("Supplier");
        primary.setManufacturerOrganization(supplier);
        link(primary, supplier, "A", "First");
        link(source, supplier, "A", "Second");
        analogs.add(source.getId(), analog.getId());
        analogs.add(primary.getId(), source.getId());
        Project project = project("MERGE");
        configuration(project, primary, "2");
        configuration(project, source, "3");
        entities.flush();
        lifecycle.archive(Directory.ITEMS, List.of(source.getId()), true);
        lifecycle.merge(Directory.ITEMS, List.of(primary.getId(), source.getId()), primary.getId(), Map.of());
        assertThat(configuration.findByProject(project.getId())).singleElement()
                .satisfies(row -> assertThat(row.getRequiredQuantity()).isEqualByComparingTo("5"));
        assertThat(catalog.findById(primary.getId()).getManufacturerOrganization().getId()).isEqualTo(supplier.getId());
        assertThat(analogs.areAnalogs(primary.getId(), analog.getId())).isTrue();
        assertThat(analogs.relations(primary.getId())).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from item_suppliers", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select notes from item_suppliers", String.class)).contains("First", "Second");
    }

    @Test
    void catalogMergeKeepsProcurementInvoiceReceiptActAndMaterialTransferReferences() {
        CatalogItem primary = item("Primary with history");
        CatalogItem source = item("Source with history");
        Organization supplier = organization("Historical supplier");
        Project project = project("CATALOG-HISTORY");
        ProjectItem target = configuration(project, primary, "2");
        ProjectItem original = configuration(project, source, "1");
        entities.flush();
        long originalAllocation = original.getAllocations().getFirst().getId();
        long order = insert("procurements", Map.of("project_id", project.getId(), "supplier_id", supplier.getId(), "sequence_number", 1,
                "created_at", Instant.now(), "updated_at", Instant.now()));
        long orderLine = procurementLine(order, original.getId());
        long invoice = insert("supplier_invoices", Map.of("supplier_id", supplier.getId(), "invoice_number", "HISTORY",
                "invoice_date", LocalDate.now(), "currency_code", "RUB", "created_at", Instant.now(), "updated_at", Instant.now()));
        long invoiceLine = insert("supplier_invoice_lines",
                Map.of("supplier_invoice_id", invoice, "procurement_line_id", orderLine, "quantity", 1));
        long receipt = insert("supplier_deliveries", Map.of("procurement_id", order, "received_date", LocalDate.now(),
                "created_at", Instant.now(), "updated_at", Instant.now()));
        insert("supplier_delivery_lines", Map.of("supplier_delivery_id", receipt, "supplier_invoice_line_id", invoiceLine,
                "procurement_line_id", orderLine, "quantity", 1));
        long act = insert("transfer_acts",
                Map.of("project_id", project.getId(), "manufacturer_organization_id", supplier.getId(), "number", 1,
                        "act_year", 2026, "act_date", LocalDate.now(), "delivered_date", LocalDate.now(), "received_date", LocalDate.now(),
                        "delivered_by", "A", "received_by", "B", "created_at", Instant.now()));
        long actLine = insert("transfer_act_items", Map.of("transfer_act_id", act, "project_item_allocation_id", originalAllocation,
                "quantity", 1));
        long material = insert("material_transfers", Map.of("project_id", project.getId(), "recipient_organization_id", supplier.getId(),
                "transfer_date", LocalDate.now(), "created_at", Instant.now(), "updated_at", Instant.now(), "export_storage_key",
                "original.xlsx"));
        long materialLine = insert("material_transfer_items", Map.of("material_transfer_id", material, "project_item_id", original.getId(),
                "quantity", 1));
        insert("material_transfer_invoice_allocations",
                Map.of("material_transfer_item_id", materialLine, "supplier_invoice_line_id", invoiceLine, "quantity", 1));
        assertThat(lifecycle.preview(Directory.ITEMS, List.of(source.getId())).entries().getFirst().dependencies())
                .filteredOn(DirectoryLifecycleService.Dependency::blocking).hasSize(6);
        lifecycle.merge(Directory.ITEMS, List.of(primary.getId(), source.getId()), primary.getId(), Map.of());
        assertThat(jdbc.queryForObject("select project_item_id from procurement_lines where id=?", Long.class, orderLine))
                .isEqualTo(target.getId());
        assertThat(jdbc.queryForObject("select project_item_id from material_transfer_items where id=?", Long.class, materialLine))
                .isEqualTo(target.getId());
        assertThat(jdbc.queryForObject("select project_item_allocation_id from transfer_act_items where id=?", Long.class, actLine))
                .isEqualTo(target.getAllocations().getFirst().getId());
        assertThat(jdbc.queryForObject("select count(*) from supplier_delivery_lines where procurement_line_id=?", Long.class, orderLine))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from material_transfer_invoice_allocations where supplier_invoice_line_id=?",
                Long.class, invoiceLine)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select export_storage_key from material_transfers where id=?", String.class, material))
                .isEqualTo("original.xlsx");
    }

    private long insert(String table, Map<String, ?> values) {
        if (List.of("transfer_acts", "material_transfers", "laser_cutting_orders").contains(table)) {
            var params = new java.util.HashMap<String, Object>(values);
            var project = entities.find(Project.class, values.get("project_id"));
            params.put("contract_line_id", ru.yurch.engflow.TestContract.active(entities, project).getId());
            values = params;
        }
        return new org.springframework.jdbc.core.simple.SimpleJdbcInsert(jdbc).withTableName(table)
                .usingColumns(values.keySet().toArray(String[]::new)).usingGeneratedKeyColumns("id").executeAndReturnKey(values)
                .longValue();
    }

    private long procurementLine(long order, long item) {
        return insert("procurement_lines", Map.of("procurement_id", order, "project_item_id", item, "requested_quantity", 1,
                "created_at", Instant.now(), "updated_at", Instant.now()));
    }

    private Organization organization(String name) {
        Organization organization = new Organization();
        organization.setName(name);
        organization.getRoles().add(OrganizationRole.SUPPLIER);
        entities.persist(organization);
        return organization;
    }

    private CatalogItem item(String name) {
        CatalogItem item = new CatalogItem();
        item.setName(name);
        item.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        entities.persist(item);
        return item;
    }

    private void link(CatalogItem item, Organization supplier, String article, String notes) {
        ItemSupplier link = new ItemSupplier();
        link.setCatalogItem(item);
        link.setSupplier(supplier);
        link.setSupplierArticle(article);
        link.setNotes(notes);
        entities.persist(link);
    }

    private void contact(Organization organization, String name) {
        Contact contact = new Contact();
        contact.setFullName(name);
        contact.setOrganization(organization);
        entities.persist(contact);
    }

    private Project project(String designation) {
        Project project = new Project();
        project.setName("Project");
        project.setDesignation(designation);
        entities.persist(project);
        return project;
    }

    private ProjectItem configuration(Project project, CatalogItem catalogItem, String quantity) {
        ProjectItem row = new ProjectItem();
        row.setProject(project);
        row.setCatalogItem(catalogItem);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(row);
        allocation.setQuantity(new BigDecimal(quantity));
        row.getAllocations().add(allocation);
        entities.persist(row);
        return row;
    }
}
