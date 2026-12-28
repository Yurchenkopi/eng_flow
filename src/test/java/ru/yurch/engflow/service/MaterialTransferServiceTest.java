package ru.yurch.engflow.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.MaterialTransfer;
import ru.yurch.engflow.model.MaterialTransferInvoiceAllocation;
import ru.yurch.engflow.model.MaterialTransferItem;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.repository.CatalogItemRepository;
import ru.yurch.engflow.repository.MeasurementUnitRepository;
import ru.yurch.engflow.repository.OrganizationRepository;
import ru.yurch.engflow.repository.ProcurementLineRepository;
import ru.yurch.engflow.repository.ProcurementRepository;
import ru.yurch.engflow.repository.ProjectItemRepository;
import ru.yurch.engflow.repository.ProjectRepository;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;
import ru.yurch.engflow.repository.SupplierInvoiceRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@org.springframework.security.test.context.support.WithMockUser(username = "test-admin", roles = "ADMIN")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
@TestPropertySource(
        properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_material_transfer;MODE=PostgreSQL;"
                + "DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class MaterialTransferServiceTest {

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager contractManager;

    @TempDir
    static Path storageRoot;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("engflow.storage.root", storageRoot::toString);
    }

    @Autowired
    MaterialTransferService transfers;
    @Autowired
    SupplierInvoiceService supplierInvoices;
    @Autowired
    ProjectRepository projects;
    @Autowired
    OrganizationRepository organizations;
    @Autowired
    CatalogItemRepository catalogItems;
    @Autowired
    MeasurementUnitRepository units;
    @Autowired
    ProjectItemRepository projectItems;
    @Autowired
    ProcurementRepository procurements;
    @Autowired
    ProcurementLineRepository procurementLines;
    @Autowired
    SupplierInvoiceRepository invoices;
    @Autowired
    SupplierInvoiceLineRepository invoiceLines;
    @Autowired
    FileStorageService storage;
    @Autowired
    EntityManager entityManager;

    @Test
    void fractionalPackagesCanBeDistributedInTheTransferNoteWithoutRounding() {
        Fixture f = fixture("MT-PACK", "2");
        f.item().getCatalogItem().setMeasurementUnit(units.findByName("уп.").orElseThrow());
        invoiceLine(f, "PACK-1", LocalDate.of(2026, 9, 1), "1.00");
        var draft = transfers.prepare(f.project().getId(), List.of(f.item().getId()));
        draft.setRecipientOrganization(f.recipient());
        draft.getItems().getFirst().setQuantity(new BigDecimal("0.3333"));
        draft.getItems().getFirst().getInvoiceAllocations().getFirst().setQuantity(new BigDecimal("0.25"));
        var saved = transfers.create(draft).getItems().getFirst();
        assertThat(saved.getQuantity()).isEqualByComparingTo("0.3333");
        assertThat(saved.getUnallocatedQuantity()).isEqualByComparingTo("0.0833");
    }

    @Test
    void fifoCanBeManuallyChangedAndIsStoredAsSnapshot() {
        Fixture fixture = fixture("MT-FIFO", "10");
        invoiceLine(fixture, "100", LocalDate.of(2026, 9, 1), "4");
        invoiceLine(fixture, "125", LocalDate.of(2026, 9, 5), "6");

        MaterialTransfer draft = transfers.prepare(fixture.project().getId(), List.of(fixture.item().getId()));
        assertThat(draft.getItems().getFirst().getInvoiceAllocations()).extracting(value -> value.getQuantity())
                .containsExactly(new BigDecimal("4"), new BigDecimal("6"));
        draft.getItems().getFirst().setQuantity(new BigDecimal("7"));
        draft.getItems().getFirst().getInvoiceAllocations().get(0).setQuantity(new BigDecimal("2"));
        draft.getItems().getFirst().getInvoiceAllocations().get(1).setQuantity(new BigDecimal("5"));
        draft.setRecipientOrganization(fixture.recipient());

        MaterialTransfer saved = transfers.create(draft);
        MaterialTransfer loaded = transfers.findById(saved.getId());
        assertThat(loaded.getRecipientOrganization().getId()).isEqualTo(fixture.recipient().getId());
        assertThat(loaded.getItems().getFirst().getInvoiceAllocations()).extracting(value -> value.getQuantity())
                .containsExactly(new BigDecimal("2"), new BigDecimal("5"));
        assertThat(loaded.getItems().getFirst().getUnallocatedQuantity()).isZero();
        assertThat(storage.exists(saved.getExportStorageKey())).isTrue();
    }

    @Test
    void missingInvoicesBecomeUnallocatedAndDoNotBlockTransfer() {
        Fixture fixture = fixture("MT-MISSING", "10");
        invoiceLine(fixture, "100", LocalDate.of(2026, 9, 1), "6");
        MaterialTransfer draft = transfers.prepare(fixture.project().getId(), List.of(fixture.item().getId()));
        draft.setRecipientOrganization(fixture.recipient());
        MaterialTransfer saved = transfers.create(draft);
        assertThat(transfers.findById(saved.getId()).getItems().getFirst().getUnallocatedQuantity())
                .isEqualByComparingTo("4");

        Fixture noInvoice = fixture("MT-NONE", "3");
        MaterialTransfer withoutInvoice = transfers.prepare(noInvoice.project().getId(), List.of(noInvoice.item().getId()));
        withoutInvoice.setRecipientOrganization(noInvoice.recipient());
        assertThat(transfers.create(withoutInvoice).getId()).isNotNull();
    }

    @Test
    void rechecksCurrentInvoiceCapacityEvenIfAnOlderLineWasAlreadyLoaded() {
        Fixture fixture = fixture("MT-BATCH", "10");
        var line = invoiceLine(fixture, "101", LocalDate.of(2026, 9, 1), "6");
        var draft = transfers.prepare(fixture.project().getId(), List.of(fixture.item().getId()));
        draft.setRecipientOrganization(fixture.recipient());
        entityManager.createQuery("update SupplierInvoiceLine l set l.quantity=2 where l.id=:id")
                .setParameter("id", line.getId()).executeUpdate();
        assertThatThrownBy(() -> transfers.create(draft)).hasMessageContaining("доступный остаток");
    }

    @Test
    void validationRejectsLineCapacityAndCrossProjectReferences() {
        Fixture first = fixture("MT-A", "10");
        SupplierInvoiceLine line = invoiceLine(first, "100", LocalDate.of(2026, 9, 1), "6");
        MaterialTransfer draft = transfers.prepare(first.project().getId(), List.of(first.item().getId()));
        draft.setRecipientOrganization(first.recipient());
        draft.getItems().getFirst().getInvoiceAllocations().getFirst().setQuantity(new BigDecimal("7"));
        assertThatThrownBy(() -> transfers.create(draft)).hasMessageContaining("доступный остаток");

        Fixture other = fixture("MT-B", "2");
        SupplierInvoiceLine foreign = invoiceLine(other, "200", LocalDate.of(2026, 9, 2), "2");
        draft.getItems().getFirst().getInvoiceAllocations().getFirst().setQuantity(BigDecimal.ONE);
        draft.getItems().getFirst().getInvoiceAllocations().getFirst().setSupplierInvoiceLine(foreign);
        assertThatThrownBy(() -> transfers.create(draft)).hasMessageContaining("не относится");
        assertThat(line.getId()).isNotNull();
    }

    @Test
    void invoiceLineUsedByMaterialTransferCannotBeDeleted() {
        Fixture fixture = fixture("MT-INVOICE-DELETE", "4");
        SupplierInvoiceLine line = invoiceLine(fixture, "DELETE-1", LocalDate.of(2026, 9, 24), "4");
        MaterialTransfer draft = transfers.prepare(fixture.project().getId(), List.of(fixture.item().getId()));
        draft.setRecipientOrganization(fixture.recipient());
        transfers.create(draft);

        assertThatThrownBy(() -> supplierInvoices.deleteLine(
                fixture.project().getId(),
                fixture.procurementLine().getProcurement().getId(),
                line.getSupplierInvoice().getId(),
                line.getId()))
                .hasMessageContaining("используется в накладной");
        SupplierInvoiceLine reduced = new SupplierInvoiceLine();
        reduced.setQuantity(new BigDecimal("3"));
        assertThatThrownBy(() -> supplierInvoices.updateLine(
                fixture.project().getId(),
                fixture.procurementLine().getProcurement().getId(),
                line.getSupplierInvoice().getId(),
                line.getId(),
                reduced))
                .hasMessageContaining("ниже уже указанного в накладных");
        assertThat(invoiceLines.existsById(line.getId())).isTrue();
    }

    @Test
    void previousUsageReducesFifoCapacityAndEditExcludesItself() {
        Fixture fixture = fixture("MT-USED", "10");
        invoiceLine(fixture, "100", LocalDate.of(2026, 9, 1), "10");
        MaterialTransfer first = transfers.prepare(fixture.project().getId(), List.of(fixture.item().getId()));
        first.setRecipientOrganization(fixture.recipient());
        first.getItems().getFirst().setQuantity(new BigDecimal("6"));
        first.getItems().getFirst().getInvoiceAllocations().getFirst().setQuantity(new BigDecimal("6"));
        first = transfers.create(first);
        Long firstId = first.getId();

        MaterialTransfer second = transfers.prepare(fixture.project().getId(), List.of(fixture.item().getId()));
        assertThat(second.getItems().getFirst().getInvoiceAllocations().getFirst().getQuantity())
                .isEqualByComparingTo("4");
        second.setRecipientOrganization(fixture.recipient());
        transfers.create(second);
        MaterialTransfer edit = transfers.prepareForEdit(firstId);
        edit.getItems().getFirst().setQuantity(new BigDecimal("6"));
        assertThat(transfers.update(firstId, edit).getItems().getFirst().getInvoiceAllocations().getFirst().getQuantity())
                .isEqualByComparingTo("6");
        edit = transfers.prepareForEdit(firstId);
        edit.getItems().getFirst().setQuantity(new BigDecimal("7"));
        edit.getItems().getFirst().getInvoiceAllocations().getFirst().setQuantity(new BigDecimal("7"));
        MaterialTransfer overLimit = edit;
        assertThatThrownBy(() -> transfers.update(firstId, overLimit)).hasMessageContaining("доступный остаток");
    }

    @Test
    void projectListLoadsWithoutFetchingTwoBagCollectionsAtOnce() {
        Fixture fixture = fixture("MT-LIST", "3");
        invoiceLine(fixture, "300", LocalDate.of(2026, 9, 10), "3");
        MaterialTransfer draft = transfers.prepare(fixture.project().getId(), List.of(fixture.item().getId()));
        draft.setRecipientOrganization(fixture.recipient());
        transfers.create(draft);
        entityManager.flush();
        entityManager.clear();

        assertThat(transfers.findByProject(fixture.project().getId())).hasSize(1);
    }

    @Test
    void quantityUsesMeasurementUnitStep() {
        Fixture fixture = fixture("MT-STEP", "3");
        invoiceLine(fixture, "400", LocalDate.of(2026, 9, 11), "3");
        MaterialTransfer draft = transfers.prepare(fixture.project().getId(), List.of(fixture.item().getId()));
        draft.setRecipientOrganization(fixture.recipient());
        draft.getItems().getFirst().setQuantity(new BigDecimal("1.5"));
        assertThatThrownBy(() -> transfers.create(draft)).hasMessageContaining("кратно шагу 1");

        draft.getItems().getFirst().setQuantity(BigDecimal.ONE);
        draft.getItems().getFirst().getInvoiceAllocations().getFirst().setQuantity(new BigDecimal("0.5"));
        assertThatThrownBy(() -> transfers.create(draft)).hasMessageContaining("кратно шагу 1");
    }

    @Test
    void addAndRemoveRowsAndDeleteSelectedTransfers() {
        Fixture first = fixture("MT-ROWS", "3");
        CatalogItem secondCatalog = new CatalogItem();
        secondCatalog.setName("Дополнительный материал");
        secondCatalog.setMeasurementUnit(first.item().getCatalogItem().getMeasurementUnit());
        secondCatalog = catalogItems.save(secondCatalog);
        ProjectItem second = new ProjectItem();
        second.setProject(first.project());
        second.setCatalogItem(secondCatalog);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(second);
        allocation.setQuantity(new BigDecimal("2"));
        second.getAllocations().add(allocation);
        second = projectItems.save(second);
        ProcurementLine secondProcurementLine = new ProcurementLine();
        secondProcurementLine.setProcurement(first.procurementLine().getProcurement());
        secondProcurementLine.setProjectItem(second);
        secondProcurementLine.setRequestedQuantity(new BigDecimal("2"));
        secondProcurementLine = procurementLines.save(secondProcurementLine);
        SupplierInvoice secondInvoice = new SupplierInvoice();
        secondInvoice.setSupplier(first.supplier());
        secondInvoice.setInvoiceNumber("ROWS-2");
        secondInvoice.setInvoiceDate(LocalDate.of(2026, 9, 22));
        secondInvoice = invoices.save(secondInvoice);
        SupplierInvoiceLine secondInvoiceLine = new SupplierInvoiceLine();
        secondInvoiceLine.setSupplierInvoice(secondInvoice);
        secondInvoiceLine.setProcurementLine(secondProcurementLine);
        secondInvoiceLine.setQuantity(new BigDecimal("2"));
        invoiceLines.save(secondInvoiceLine);
        Long secondId = second.getId();
        MaterialTransfer draft = transfers.prepare(first.project().getId(), List.of(first.item().getId()));
        draft.setRecipientOrganization(first.recipient());
        MaterialTransfer saved = transfers.create(draft);
        String initialStorageKey = saved.getExportStorageKey();
        assertThat(transfers.availableProjectItems(saved.getId())).extracting(ProjectItem::getId).contains(second.getId());

        transfers.addItem(saved.getId(), second.getId());
        entityManager.flush();
        entityManager.clear();
        MaterialTransfer afterAdd = transfers.findById(saved.getId());
        assertThat(afterAdd.getItems()).hasSize(2);
        assertThat(afterAdd.getExportStorageKey()).isEqualTo(initialStorageKey);
        MaterialTransferItem added = afterAdd.getItems().stream()
                .filter(item -> item.getProjectItem().getId().equals(secondId)).findFirst().orElseThrow();
        assertThat(added.getInvoiceAllocations()).singleElement()
                .satisfies(value -> assertThat(value.getMaterialTransferItem().getId()).isEqualTo(added.getId()));
        try (var workbook = WorkbookFactory.create(storage.resource(afterAdd.getExportStorageKey()).getInputStream())) {
            assertThat(workbook.getSheetAt(0)).anySatisfy(row -> assertThat(row)
                    .anySatisfy(cell -> assertThat(cell.toString()).contains("Дополнительный материал")));
        } catch (java.io.IOException exception) {
            throw new java.io.UncheckedIOException(exception);
        }
        assertThatThrownBy(() -> transfers.addItem(saved.getId(), secondId)).hasMessageContaining("уже есть");
        assertThatThrownBy(() -> transfers.removeItem(saved.getId(), Long.MAX_VALUE)).hasMessageContaining("не принадлежит");
        Long rowId = transfers.findById(saved.getId()).getItems().stream()
                .filter(item -> item.getProjectItem().getId().equals(secondId)).findFirst().orElseThrow().getId();
        transfers.removeItem(saved.getId(), rowId);
        assertThat(transfers.findById(saved.getId()).getItems()).hasSize(1);
        Long lastId = transfers.findById(saved.getId()).getItems().getFirst().getId();
        assertThatThrownBy(() -> transfers.removeItem(saved.getId(), lastId)).hasMessageContaining("хотя бы одну");

        Fixture foreign = fixture("MT-FOREIGN-DELETE", "1");
        MaterialTransfer foreignTransfer = transfers.prepare(foreign.project().getId(), List.of(foreign.item().getId()));
        foreignTransfer.setRecipientOrganization(foreign.recipient());
        foreignTransfer = transfers.create(foreignTransfer);
        Long foreignId = foreignTransfer.getId();
        assertThatThrownBy(() -> transfers.deleteSelected(first.project().getId(), List.of(saved.getId(), foreignId)))
                .hasMessageContaining("не принадлежит");
        assertThat(transfers.findByProject(first.project().getId())).hasSize(1);
        transfers.deleteSelected(first.project().getId(), List.of(saved.getId()));
        assertThat(transfers.findByProject(first.project().getId())).isEmpty();
    }

    private Fixture fixture(String designation, String quantity) {
        Project project = new Project();
        project.setDesignation(designation);
        project.setName("Проект");
        project = projects.save(project);
        ru.yurch.engflow.TestContract.active(contractManager, project);
        Organization recipient = new Organization();
        recipient.setName("Получатель " + designation);
        recipient = organizations.save(recipient);
        Organization supplier = new Organization();
        supplier.setName("Поставщик " + designation);
        supplier = organizations.save(supplier);
        CatalogItem catalog = new CatalogItem();
        catalog.setName("Материал " + designation);
        catalog.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        catalog = catalogItems.save(catalog);
        ProjectItem item = new ProjectItem();
        item.setProject(project);
        item.setCatalogItem(catalog);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(item);
        allocation.setQuantity(new BigDecimal(quantity));
        item.getAllocations().add(allocation);
        item = projectItems.save(item);
        Procurement procurement = new Procurement();
        procurement.assignContract(ru.yurch.engflow.TestContract.active(contractManager, project));
        procurement.setProject(project);
        procurement.setSupplier(supplier);
        procurement.setSequenceNumber(1);
        procurement = procurements.save(procurement);
        ProcurementLine procurementLine = new ProcurementLine();
        procurementLine.setProcurement(procurement);
        procurementLine.setProjectItem(item);
        procurementLine.setRequestedQuantity(new BigDecimal(quantity));
        procurementLine = procurementLines.save(procurementLine);
        return new Fixture(project, item, recipient, supplier, procurementLine);
    }

    private SupplierInvoiceLine invoiceLine(Fixture fixture, String number, LocalDate date, String quantity) {
        SupplierInvoice invoice = new SupplierInvoice();
        invoice.setSupplier(fixture.supplier());
        invoice.setInvoiceNumber(number);
        invoice.setInvoiceDate(date);
        invoice = invoices.save(invoice);
        SupplierInvoiceLine line = new SupplierInvoiceLine();
        line.setSupplierInvoice(invoice);
        line.setProcurementLine(fixture.procurementLine());
        line.setQuantity(new BigDecimal(quantity));
        return invoiceLines.save(line);
    }

    private record Fixture(Project project, ProjectItem item, Organization recipient, Organization supplier,
            ProcurementLine procurementLine) {
    }
}
