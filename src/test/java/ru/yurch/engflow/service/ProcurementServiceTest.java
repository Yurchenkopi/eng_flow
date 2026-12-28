package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.io.TempDir;
import ru.yurch.engflow.repository.SupplierInvoiceRepository;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.ItemSupplier;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.ProcurementStatus;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectAssembly;
import ru.yurch.engflow.model.ProjectStatus;
import ru.yurch.engflow.model.ProjectSubsection;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;
import ru.yurch.engflow.service.Dashboard.Category;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.model.SupplierDelivery;
import ru.yurch.engflow.model.SupplierDeliveryLine;
import ru.yurch.engflow.repository.CatalogItemRepository;
import ru.yurch.engflow.repository.ItemSupplierRepository;
import ru.yurch.engflow.repository.MeasurementUnitRepository;
import ru.yurch.engflow.repository.OrganizationRepository;
import ru.yurch.engflow.repository.ProjectItemRepository;
import ru.yurch.engflow.repository.ProjectRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@org.springframework.security.test.context.support.WithMockUser(username = "test-admin", roles = "ADMIN")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
@Transactional
@TestPropertySource(
        properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_procurement;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class ProcurementServiceTest {

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager contractManager;
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.transaction.support.TransactionTemplate contractTx;

    private Long activeLine(Project project) {
        return contractTx.execute(status -> ru.yurch.engflow.TestContract.active(contractManager, project).getId());
    }

    @TempDir
    static Path storageRoot;

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) {
        registry.add("engflow.storage.root", storageRoot::toString);
    }

    @Autowired
    SupplierInvoiceRepository invoiceRepository;
    @Autowired
    SupplierInvoiceLineRepository invoiceLineRepository;

    @Autowired
    ProcurementService procurements;
    @Autowired
    SupplierInvoiceService invoices;
    @Autowired
    SupplierDeliveryService deliveries;
    @Autowired
    ProjectCostCalculationService projectCosts;
    @Autowired
    ProjectItemService projectItemService;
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
    ItemSupplierRepository itemSuppliers;
    @Autowired
    EntityManager entityManager;

    @Test
    void projectSupportsMultipleProcurementsAndItemCanUseTwoSuppliers() {
        Project project = project("ИТ901");
        ProjectItem item = item(project, "Клапан", "12");
        Procurement first = procurement(project, supplier("A"));
        Procurement second = procurement(project, supplier("B"));
        addLine(first, item, "2");
        addLine(second, item, "10");
        assertThat(procurements.findByProject(project.getId())).hasSize(2);
        assertThat(procurements.lines(first.getId())).hasSize(1);
        assertThat(procurements.progress(item).requestedQuantity()).isZero();
    }

    @Test
    void rfqAndPaymentFactsDetermineStatusAndAggregateAcrossSuppliers() {
        Project project = project("ИТ902");
        ProjectItem item = item(project, "Датчик", "12");
        assertThat(procurements.progress(item).status()).isEqualTo(ProcurementStatus.NOT_PLANNED);
        Procurement first = procurement(project, supplier("A"));
        Procurement second = procurement(project, supplier("B"));
        ProcurementLine firstLine = addLine(first, item, "2");
        ProcurementLine secondLine = addLine(second, item, "10");
        assertThat(procurements.progress(item).status()).isEqualTo(ProcurementStatus.PLANNED);
        procurements.markRfqSent(project.getId(), first.getId());
        assertThat(procurements.progress(item).status()).isEqualTo(ProcurementStatus.PARTIALLY_REQUESTED);
        SupplierInvoice paid = invoice(project, first, "100");
        addInvoiceLine(project, first, paid, firstLine, "2");
        SupplierInvoice pending = invoice(project, second, "101");
        addInvoiceLine(project, second, pending, secondLine, "10");
        assertThat(procurements.progress(item).status()).isEqualTo(ProcurementStatus.PARTIALLY_REQUESTED);
        invoices.submitForPayment(project.getId(), first.getId(), paid.getId());
        ProcurementProgress progress = procurements.progress(item);
        assertThat(progress.status()).isEqualTo(ProcurementStatus.PARTIALLY_ORDERED);
        assertThat(progress.orderedQuantity()).isEqualByComparingTo("2");
        assertThat(progress.getDisplay()).isEqualTo("Заказано: 2 / 12");
        invoices.submitForPayment(project.getId(), second.getId(), pending.getId());
        assertThat(procurements.progress(item).orderedQuantity()).isEqualByComparingTo("12");
    }

    @Test
    void procurementLineCanSplitAcrossInvoicesButCannotExceedRequested() {
        Project project = project("ИТ903");
        ProjectItem item = item(project, "Труба", "10");
        Procurement procurement = procurement(project, supplier("A"));
        ProcurementLine line = addLine(procurement, item, "10");
        SupplierInvoice first = invoice(project, procurement, "100");
        SupplierInvoice second = invoice(project, procurement, "101");
        addInvoiceLine(project, procurement, first, line, "4");
        assertThat(invoices.remainingToInvoice(List.of(line)).get(line.getId())).isEqualByComparingTo("6");
        addInvoiceLine(project, procurement, second, line, "6");
        SupplierInvoice third = invoice(project, procurement, "102");
        assertThat(invoices.availableProcurementLines(project.getId(), procurement.getId(), third.getId())).isEmpty();
        assertThatThrownBy(() -> addInvoiceLine(project, procurement, third, line, "1")).hasMessageContaining("превышает");
    }

    @Test
    void invoiceCanContainMultipleProcurementLines() {
        Project project = project("ИТ904");
        ProjectItem first = item(project, "Клапан", "3");
        ProjectItem second = item(project, "Штуцер", "4");
        Procurement procurement = procurement(project, supplier("A"));
        ProcurementLine firstLine = addLine(procurement, first, "3");
        ProcurementLine secondLine = addLine(procurement, second, "4");
        SupplierInvoice invoice = invoice(project, procurement, "200");
        addInvoiceLine(project, procurement, invoice, firstLine, "3");
        addInvoiceLine(project, procurement, invoice, secondLine, "4");
        assertThat(invoices.lines(invoice.getId())).hasSize(2);
    }

    @Test
    void rejectsWrongSupplierProjectAndProcurementReferences() {
        Project firstProject = project("ИТ905");
        Project secondProject = project("ИТ906");
        ProjectItem foreign = item(secondProject, "Чужая позиция", "1");
        Procurement invalid = new Procurement();
        Organization customer = supplier("Заказчик");
        customer.getRoles().clear();
        customer.getRoles().add(OrganizationRole.CUSTOMER);
        organizations.save(customer);
        invalid.setSupplier(customer);
        assertThatThrownBy(() -> procurements.create(firstProject.getId(), invalid)).hasMessageContaining("роли поставщика");
        Procurement first = procurement(firstProject, supplier("A"));
        ProcurementLine foreignLine = new ProcurementLine();
        foreignLine.setProjectItem(foreign);
        foreignLine.setRequestedQuantity(BigDecimal.ONE);
        assertThatThrownBy(() -> procurements.addLine(firstProject.getId(), first.getId(), foreignLine)).hasMessageContaining("не найдена");
        ProjectItem local = item(firstProject, "Своя позиция", "2");
        ProcurementLine localLine = addLine(first, local, "2");
        Procurement other = procurement(firstProject, supplier("B"));
        SupplierInvoice otherInvoice = invoice(firstProject, other, "300");
        SupplierInvoiceLine wrong = new SupplierInvoiceLine();
        wrong.setProcurementLine(localLine);
        wrong.setQuantity(BigDecimal.ONE);
        assertThatThrownBy(() -> invoices.addLine(firstProject.getId(), other.getId(), otherInvoice.getId(), wrong))
                .hasMessageContaining("не принадлежит");
    }

    @Test
    void invoiceFileIsStoredReadableReplaceableAndRemovable() {
        Project project = project("ИТ907");
        Procurement procurement = procurement(project, supplier("A"));
        SupplierInvoice value = new SupplierInvoice();
        value.setInvoiceNumber("400");
        value.setInvoiceDate(LocalDate.now());
        MockMultipartFile file = new MockMultipartFile("file", "invoice.pdf", "application/pdf", "pdf-data".getBytes());
        SupplierInvoice saved = invoices.create(project.getId(), procurement.getId(), value, file);
        String date = LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        assertThat(saved.getFileOriginalName()).isEqualTo("A_сч400_от_" + date + ".pdf");
        assertThat(invoices.file(saved.getId()).exists()).isTrue();
        SupplierInvoice update = new SupplierInvoice();
        update.setInvoiceNumber(saved.getInvoiceNumber());
        update.setInvoiceDate(saved.getInvoiceDate());
        MockMultipartFile replacement = new MockMultipartFile("file", "replacement.png", "image/png", "image-data".getBytes());
        invoices.update(project.getId(), procurement.getId(), saved.getId(), update, replacement);
        assertThat(invoices.find(project.getId(), procurement.getId(), saved.getId()).getFileOriginalName())
                .isEqualTo("A_сч400_от_" + date + ".png");
        invoices.deleteFile(project.getId(), procurement.getId(), saved.getId());
        assertThat(invoices.find(project.getId(), procurement.getId(), saved.getId()).hasFile()).isFalse();
    }

    @Test
    void createsNumberedProcurementFromSelectedConfigurationRows() {
        Project project = project("ИТ908");
        ProjectItem first = item(project, "\u041a\u043b\u0430\u043f\u0430\u043d", "4");
        ProjectItem second = item(project, "\u0428\u0442\u0443\u0446\u0435\u0440", "6");
        Organization supplier = supplier("Пневматика");
        relate(first, supplier);
        relate(second, supplier);
        Procurement saved = procurements.createFromConfiguration(project.getId(), supplier.getId(), Set.of(first.getId(), second.getId()),
                false);
        assertThat(saved.getSupplier().getId()).isEqualTo(supplier.getId());
        assertThat(saved.getSequenceNumber()).isEqualTo(1);
        assertThat(saved.getDisplayNumber()).startsWith("Пневматика_001_");
        assertThat(saved.getRfqSentAt()).isNull();
        assertThat(procurements.lines(saved.getId())).hasSize(2);
    }

    @Test
    void configurationCreationRequiresRowsAndSupplier() {
        Project project = project("ИТ908-1");
        ProjectItem item = item(project, "Клапан", "4");
        assertThatThrownBy(() -> procurements.createFromConfiguration(project.getId(), null, Set.of(item.getId()), true))
                .hasMessageContaining("поставщика");
        assertThatThrownBy(() -> procurements.createFromConfiguration(project.getId(), supplier("A").getId(), Set.of(), true))
                .hasMessageContaining("позицию");
    }

    @Test
    void pieceQuantityUsesWholeNumberStep() {
        Project project = project("ИТ908-STEP");
        ProjectItem item = item(project, "Патрубок", "3");
        Procurement procurement = procurement(project, supplier("A-step"));
        assertThatThrownBy(() -> addLine(procurement, item, "2.9999")).hasMessageContaining("шагом 1");
        assertThat(addLine(procurement, item, "2").getRequestedQuantity()).isEqualByComparingTo("2");
    }

    @Test
    void deletingPartiallyPlannedItemRemovesOnlyUnplannedRemainder() {
        Project project = project("ИТ908-DELETE");
        ProjectItem item = item(project, "Патрубок удаления", "5");
        Procurement procurement = procurement(project, supplier("Delete supplier"));
        addLine(procurement, item, "2");
        assertThat(projectItemService.delete(project.getId(), item.getId())).isEqualByComparingTo("3");
        assertThat(projectItemService.findByProjectAndId(project.getId(), item.getId()).getRequiredQuantity()).isEqualByComparingTo("2");
        assertThatThrownBy(() -> projectItemService.delete(project.getId(), item.getId())).hasMessageContaining("все количество");
    }

    @Test
    void unlistedSupplierNeedsExplicitContinue() {
        Project project = project("ИТ909");
        ProjectItem item = item(project, "Клапан", "4");
        Organization supplier = supplier("Другой");
        assertThatThrownBy(() -> procurements.createFromConfiguration(project.getId(), supplier.getId(), Set.of(item.getId()), false))
                .hasMessageContaining("Подтвердите");
        assertThat(
                procurements.createFromConfiguration(project.getId(), supplier.getId(), Set.of(item.getId()), true).getSupplier().getId())
                .isEqualTo(supplier.getId());
    }

    @Test
    void sequenceIsScopedByProjectAndSupplierAndDeletedNumberIsNotReused() {
        Project firstProject = project("\u0418\u0422910");
        Project secondProject = project("\u0418\u0422911");
        Organization a = supplier("A");
        Organization b = supplier("B");
        Procurement a1 = procurement(firstProject, a);
        Procurement a2 = procurement(firstProject, a);
        Procurement b1 = procurement(firstProject, b);
        Procurement otherProjectA1 = procurement(secondProject, a);
        assertThat(a1.getSequenceNumber()).isEqualTo(1);
        assertThat(a2.getSequenceNumber()).isEqualTo(2);
        assertThat(b1.getSequenceNumber()).isEqualTo(1);
        assertThat(otherProjectA1.getSequenceNumber()).isEqualTo(1);
        procurements.delete(firstProject.getId(), a2.getId());
        assertThat(procurement(firstProject, a).getSequenceNumber()).isEqualTo(3);
    }

    @Test
    void deletingProcurementRemovesOnlyLinesAndRecalculatesPlanned() {
        Project project = project("ИТ912");
        Organization supplier = supplier("A");
        ProjectItem item = item(project, "Клапан", "10");
        Procurement procurement = procurement(project, supplier);
        addLine(procurement, item, "4");
        assertThat(procurements.progress(item).status()).isEqualTo(ProcurementStatus.PLANNED);
        procurements.delete(project.getId(), procurement.getId());
        assertThat(procurements.progress(item).status()).isEqualTo(ProcurementStatus.NOT_PLANNED);
        assertThat(projectItems.existsById(item.getId())).isTrue();
        assertThat(organizations.existsById(supplier.getId())).isTrue();
        assertThat(catalogItems.existsById(item.getCatalogItem().getId())).isTrue();
    }

    @Test
    void procurementDeletionUnlinksInvoiceLinesAndKeepsIndependentInvoice() {
        Project project = project("ИТ913");
        Procurement procurement = procurement(project, supplier("A"));
        ProjectItem item = item(project, "Удаляемая закупка", "5");
        ProcurementLine line = addLine(procurement, item, "5");
        SupplierInvoice invoice = invoice(project, procurement, "500");
        SupplierInvoiceLine invoiceLine = addInvoiceLine(project, procurement, invoice, line, "5");
        assertThat(procurements.progress(item).orderedQuantity()).isZero();
        procurements.delete(project.getId(), procurement.getId());
        assertThat(procurements.lines(procurement.getId())).isEmpty();
        assertThat(invoiceRepository.existsById(invoice.getId())).isTrue();
        assertThat(invoiceLineRepository.existsById(invoiceLine.getId())).isFalse();
        assertThat(projectItems.existsById(item.getId())).isTrue();
        assertThat(procurements.progress(item).plannedQuantity()).isZero();
        assertThat(procurements.progress(item).orderedQuantity()).isZero();
        assertThat(procurements.findByProject(project.getId())).isEmpty();
    }

    @Test
    void bulkItemDeletionKeepsCatalogAndUnselectedItems() {
        Project project = project("BULK-ITEMS");
        ProjectItem first = item(project, "Первый", "2");
        ProjectItem second = item(project, "Второй", "3");
        ProjectItem keep = item(project, "Оставить", "4");
        projectItemService.deleteSelected(project.getId(), List.of(first.getId(), second.getId()));
        projectItems.flush();
        assertThat(projectItems.existsById(first.getId())).isFalse();
        assertThat(projectItems.existsById(second.getId())).isFalse();
        assertThat(projectItems.existsById(keep.getId())).isTrue();
        assertThat(catalogItems.existsById(first.getCatalogItem().getId())).isTrue();
        assertThat(catalogItems.existsById(second.getCatalogItem().getId())).isTrue();
    }

    @Test
    void suppliersSortByDisplayedNameWithStableTieBreaker() {
        Project project = project("SORT-SUPPLIERS");
        Organization shortNamed = supplier("Zulu legal name");
        shortNamed.setShortName("Alpha");
        Procurement first = procurement(project, shortNamed);
        Procurement second = procurement(project, supplier("Beta"));
        Procurement third = procurement(project, shortNamed);
        assertThat(procurements.findByProject(project.getId(), "supplier", "asc"))
                .extracting(Procurement::getId).containsExactly(first.getId(), third.getId(), second.getId());
        assertThat(procurements.findByProject(project.getId(), "supplier", "desc"))
                .extracting(Procurement::getId).containsExactly(second.getId(), first.getId(), third.getId());
    }

    @Test
    void rowPaletteIsSharedAcrossPartialAndFullStates() {
        assertThat(ProcurementStatus.NOT_PLANNED.getCssClass()).isEqualTo("procurement-planned");
        assertThat(ProcurementStatus.PLANNED.getCssClass()).isEqualTo("procurement-planned");
        assertThat(ProcurementStatus.PARTIALLY_REQUESTED.getCssClass()).isEqualTo(ProcurementStatus.REQUESTED.getCssClass());
        assertThat(ProcurementStatus.REQUESTED.getCssClass()).isEqualTo("procurement-requested");
        assertThat(ProcurementStatus.PARTIALLY_ORDERED.getCssClass()).isEqualTo(ProcurementStatus.ORDERED.getCssClass());
        assertThat(ProcurementStatus.ORDERED.getCssClass()).isEqualTo("procurement-order");
        assertThat(ProcurementStatus.RECEIVED.getCssClass()).isEqualTo("procurement-received");
    }

    @Test
    void configurationDefaultsToRemainingAndEditingCannotExceedOtherPlans() {
        Project project = project("ИТ914");
        ProjectItem item = item(project, "Клапан", "10");
        Organization firstSupplier = supplier("A");
        Organization secondSupplier = supplier("B");
        relate(item, firstSupplier);
        relate(item, secondSupplier);
        Procurement first = procurements.createFromConfiguration(project.getId(), firstSupplier.getId(), Set.of(item.getId()), false);
        ProcurementLine firstLine = procurements.lines(first.getId()).getFirst();
        assertThat(firstLine.getRequestedQuantity()).isEqualByComparingTo("10");
        procurements.updateLineQuantity(project.getId(), first.getId(), firstLine.getId(), new BigDecimal("4"));
        Procurement second = procurements.createFromConfiguration(project.getId(), secondSupplier.getId(), Set.of(item.getId()), false);
        ProcurementLine secondLine = procurements.lines(second.getId()).getFirst();
        assertThat(secondLine.getRequestedQuantity()).isEqualByComparingTo("6");
        assertThatThrownBy(() -> procurements.selectedForConfiguration(
                project.getId(), firstSupplier.getId(), Set.of(item.getId()), false))
                .hasMessageContaining("полностью добавлены в предыдущие закупки");
        assertThatThrownBy(() -> procurements.createFromConfiguration(
                project.getId(), firstSupplier.getId(), Set.of(item.getId()), false))
                .hasMessageContaining("полностью добавлены в предыдущие закупки");
        assertThat(procurements.maxAllowed(secondLine)).isEqualByComparingTo("6");
        assertThatThrownBy(() -> procurements.updateLineQuantity(project.getId(), second.getId(), secondLine.getId(), new BigDecimal("7")))
                .hasMessageContaining("допустимый остаток");
        assertThat(procurements.maxAllowed(firstLine)).isEqualByComparingTo("4");
        assertThatThrownBy(() -> procurements.updateLineQuantity(project.getId(), first.getId(), firstLine.getId(), new BigDecimal("5")))
                .hasMessageContaining("допустимый остаток");
    }

    @Test
    void activeRequestFollowsExistingLineButNotSubsequentIncreasesOrNewLines() {
        Project project = project("ИТ915");
        ProjectItem item = item(project, "Датчик", "5");
        Procurement order = procurement(project, supplier("A"));
        ProcurementLine line = addLine(order, item, "3");
        procurements.markRfqSent(project.getId(), order.getId());
        procurements.updateLineQuantity(project.getId(), order.getId(), line.getId(), BigDecimal.ONE);
        procurements.updateLineQuantity(project.getId(), order.getId(), line.getId(), new BigDecimal("4"));
        var extra = addLine(order, item(project, "Дополнительная позиция", "3"), "3");
        assertThat(procurements.requestedFor(order.getId())).isEqualByComparingTo("1");
        assertThat(procurements.status(order)).isEqualTo(ProcurementStatus.PARTIALLY_REQUESTED);
        procurements.deleteLine(project.getId(), order.getId(), extra.getId());
        procurements.cancelRfqSent(project.getId(), order.getId());
        assertThat(procurements.status(order)).isEqualTo(ProcurementStatus.PLANNED);
    }

    @Test
    void billedFloorIncludesEveryInvoiceButDoesNotDoubleCountReceivedOrLockOtherLines() {
        var project = project("BILLED-FLOOR");
        var order = procurement(project, supplier("Floor supplier"));
        var line = addLine(order, item(project, "Датчик", "12"), "10");
        var first = invoice(project, order, "FLOOR-1");
        var second = invoice(project, order, "FLOOR-2");
        addInvoiceLine(project, order, first, line, "2");
        addInvoiceLine(project, order, second, line, "3");
        invoices.submitForPayment(project.getId(), order.getId(), first.getId());
        invoices.confirmPayment(first.getId(), LocalDate.now());
        var delivery = deliveries.prepare(first.getId(), order.getId());
        delivery.getLines().getFirst().setQuantity(new BigDecimal("2"));
        deliveries.create(first.getId(), order.getId(), delivery);
        entityManager.flush();
        assertThat(procurements.minimumQuantities(order.getId()).get(line.getId())).isEqualByComparingTo("5");
        assertThatThrownBy(() -> procurements.updateLineQuantity(project.getId(), order.getId(), line.getId(), new BigDecimal("4")))
                .hasMessageContaining("Минимальное количество: 5");
        assertThatThrownBy(() -> procurements.delete(project.getId(), order.getId())).isInstanceOf(IllegalStateException.class);
        procurements.updateLineQuantity(project.getId(), order.getId(), line.getId(), new BigDecimal("5"));
        var free = addLine(order, item(project, "Позиция после оплаты", "10"), "7");
        procurements.updateLineQuantity(project.getId(), order.getId(), free.getId(), new BigDecimal("6"));
        assertThat(procurements.status(order)).isEqualTo(ProcurementStatus.PARTIALLY_RECEIVED);
        assertThat(procurements.statusesFor(List.of(order))).containsEntry(order.getId(), ProcurementStatus.PARTIALLY_RECEIVED);
        assertThat(invoices.lines(second.getId()).getFirst().getQuantity()).isEqualByComparingTo("3");
    }

    @Test
    void cannotDeleteProcurementContainingSubmittedUnpaidInvoice() {
        var project = project("SUBMITTED-PROCUREMENT");
        var order = procurement(project, supplier("Submitted supplier"));
        var line = addLine(order, item(project, "Позиция", "4"), "4");
        var invoice = invoice(project, order, "SUBMITTED");
        addInvoiceLine(project, order, invoice, line, "2");
        invoices.submitForPayment(project.getId(), order.getId(), invoice.getId());
        assertThatThrownBy(() -> procurements.delete(project.getId(), order.getId())).hasMessageContaining("передан на оплату");
        assertThat(invoices.lines(invoice.getId())).hasSize(1);
    }

    @Test
    void deleteAfterRequestPreservesLinkedLines() {
        Project project = project("ИТ915-DELETE-LINE");
        ProjectItem firstItem = item(project, "Свободная позиция", "2");
        Procurement procurement = procurement(project, supplier("Delete line supplier"));
        ProcurementLine first = addLine(procurement, firstItem, "2");
        procurements.markRfqSent(project.getId(), procurement.getId());
        procurements.deleteLine(project.getId(), procurement.getId(), first.getId());
        assertThat(procurements.lines(procurement.getId())).isEmpty();

        ProjectItem invoicedItem = item(project, "Позиция в счете", "1");
        ProcurementLine invoiced = addLine(procurement, invoicedItem, "1");
        SupplierInvoice invoice = invoice(project, procurement, "DELETE-LINE");
        addInvoiceLine(project, procurement, invoice, invoiced, "1");
        assertThatThrownBy(() -> procurements.deleteLine(project.getId(), procurement.getId(), invoiced.getId()))
                .hasMessageContaining("используется в счете");
    }

    @Autowired
    MeasurementUnitService unitSettings;

    @Test
    void configurableStepFlowsThroughContractProcurementInvoiceAndReceipt() {
        var unit = unitSettings.save(null, "нал.", "Наладочная партия", new BigDecimal("0.25"), true);
        Project project = project("ИТ-611-REC");
        var item = item(project, "Комплект крепежа", "2");
        item.getCatalogItem().setMeasurementUnit(unit);
        entityManager.flush();
        var order = procurement(project, supplier("Поставщик 611"));
        var line = addLine(order, item, "1.50");
        var bill = invoice(project, order, "СЧ-611");
        var billLine = addInvoiceLine(project, order, bill, line, "1.00");
        invoices.submitForPayment(project.getId(), order.getId(), bill.getId());
        invoices.confirmPayment(bill.getId(), LocalDate.now());
        receive(project, order, billLine, "0.25");
        entityManager.flush();
        // Allocation, plan and invoice all permit a half-unit step. Only the receipt
        // prevents it.
        assertThatThrownBy(() -> unitSettings.save(unit.getId(), unit.getName(), unit.getFullName(), new BigDecimal("0.5"), true))
                .hasMessageContaining("несовместим");
        assertThatThrownBy(() -> receive(project, order, billLine, "0.15")).hasMessageContaining("шаг");
    }

    @Test
    void deliveryDefaultsDatesAndEditingPreservesLinesWithoutUniqueConstraintErrors() {
        Project project = project("ИТ915-DELIVERY-EDIT");
        Procurement procurement = procurement(project, supplier("Delivery edit supplier"));
        ProcurementLine first = addLine(procurement, item(project, "Первый приход", "3"), "3");
        ProcurementLine second = addLine(procurement, item(project, "Второй приход", "2"), "2");
        SupplierInvoice invoice = invoice(project, procurement, "DELIVERY-EDIT");
        addInvoiceLine(project, procurement, invoice, first, "3");
        addInvoiceLine(project, procurement, invoice, second, "2");
        invoices.submitForPayment(project.getId(), procurement.getId(), invoice.getId());

        invoices.confirmPayment(invoice.getId(), LocalDate.now());
        SupplierDelivery prepared = deliveries.prepare(invoice.getId(), procurement.getId());
        assertThat(prepared.getReceivedDate()).isEqualTo(LocalDate.now());
        prepared.getLines().get(0).setQuantity(BigDecimal.ONE);
        prepared.getLines().get(1).setQuantity(BigDecimal.ONE);
        SupplierDelivery saved = deliveries.create(invoice.getId(), procurement.getId(), prepared).getFirst();
        List<Long> lineIds = saved.getLines().stream().map(SupplierDeliveryLine::getId).toList();

        SupplierDelivery edit = deliveries.prepareForEdit(project.getId(), procurement.getId(), saved.getId());
        assertThat(edit.getReceivedDate()).isEqualTo(saved.getReceivedDate());
        edit.setReceivedDate(LocalDate.now());
        edit.getLines().get(0).setQuantity(new BigDecimal("2"));
        edit.getLines().get(1).setQuantity(BigDecimal.ONE);
        SupplierDelivery updated = deliveries.update(project.getId(), procurement.getId(), saved.getId(), edit);

        assertThat(updated.getReceivedDate()).isEqualTo(LocalDate.now());
        assertThat(updated.getLines()).extracting(SupplierDeliveryLine::getId).containsExactlyElementsOf(lineIds);
        assertThat(updated.getLines()).extracting(SupplierDeliveryLine::getQuantity)
                .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .containsExactly(new BigDecimal("2"), BigDecimal.ONE);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void lineViewCalculationsWorkAfterProcurementLinesLeavePersistenceContext() {
        Project project = project("ИТ915-DETACHED");
        ProjectItem item = item(project, "Клапан отсоединенный", "5");
        Procurement procurement = procurement(project, supplier("Detached supplier"));
        addLine(procurement, item, "5");
        ProcurementLine detachedLine = procurements.lines(procurement.getId()).getFirst();
        assertThat(procurements.maxAllowed(detachedLine)).isEqualByComparingTo("5");
        assertThat(procurements.isLineQuantityEditable(detachedLine)).isTrue();
        procurements.markRfqSent(project.getId(), procurement.getId());
        assertThat(procurements.isLineQuantityEditable(detachedLine)).isTrue();
    }

    @Test
    void statusUsesMostAdvancedFactAndKeepsPartialRequestedQuantity() {
        Project project = project("ИТ916");
        ProjectItem item = item(project, "Манометр", "10");
        Procurement sent = procurement(project, supplier("A"));
        ProcurementLine sentLine = addLine(sent, item, "4");
        Procurement planned = procurement(project, supplier("B"));
        ProcurementLine plannedLine = addLine(planned, item, "6");
        assertThat(procurements.progress(item).getDisplay()).isEqualTo("В закупке: 10 / 10");
        procurements.markRfqSent(project.getId(), sent.getId());
        ProcurementProgress requested = procurements.progress(item);
        assertThat(requested.plannedQuantity()).isEqualByComparingTo("10");
        assertThat(requested.requestedQuantity()).isEqualByComparingTo("4");
        assertThat(requested.getDisplay()).isEqualTo("Запрошено: 4 / 10");
        SupplierInvoice pending = invoice(project, sent, "700");
        addInvoiceLine(project, sent, pending, sentLine, "4");
        assertThat(procurements.progress(item).getDisplay()).isEqualTo("Запрошено: 4 / 10");
        invoices.submitForPayment(project.getId(), sent.getId(), pending.getId());
        assertThat(procurements.progress(item).getDisplay()).isEqualTo("Заказано: 4 / 10");
        procurements.markRfqSent(project.getId(), planned.getId());
        assertThat(procurements.progress(item).getDisplay()).isEqualTo("Заказано: 4 / 10");
        SupplierInvoice fullyPaid = invoice(project, planned, "701");
        addInvoiceLine(project, planned, fullyPaid, plannedLine, "6");
        invoices.submitForPayment(project.getId(), planned.getId(), fullyPaid.getId());
        assertThat(procurements.progress(item).getDisplay()).isEqualTo("Заказано: 10 / 10");
    }

    @Test
    void oneInvoiceCombinesProcurementsFromDifferentProjectsForTheSameSupplier() {
        Organization supplier = supplier("Общий поставщик");
        Project firstProject = project("MULTI-INVOICE-1");
        Project secondProject = project("MULTI-INVOICE-2");
        Procurement firstProcurement = procurement(firstProject, supplier);
        Procurement secondProcurement = procurement(secondProject, supplier);
        ProjectItem firstItem = item(firstProject, "Первая позиция", "2");
        ProjectItem secondItem = item(secondProject, "Вторая позиция", "3");
        ProcurementLine firstLine = addLine(firstProcurement, firstItem, "2");
        ProcurementLine secondLine = addLine(secondProcurement, secondItem, "3");

        SupplierInvoice invoice = invoice(firstProject, firstProcurement, "MULTI-100");
        SupplierInvoiceLine firstInvoiceLine = addInvoiceLine(firstProject, firstProcurement, invoice, firstLine, "2");
        firstInvoiceLine.setUnitPrice(new BigDecimal("10"));
        invoiceLineRepository.save(firstInvoiceLine);
        SupplierInvoiceLine secondInvoiceLine = addInvoiceLine(secondProject, secondProcurement, invoice, secondLine, "3");
        secondInvoiceLine.setUnitPrice(new BigDecimal("20"));
        invoiceLineRepository.save(secondInvoiceLine);

        assertThat(invoiceRepository.count()).isEqualTo(1);
        assertThat(invoices.lines(invoice.getId())).hasSize(2);
        entityManager.flush();
        Dashboard desk = dashboard.load(Category.PAYMENT, 1);
        assertThat(desk.counts()).containsEntry(Category.PAYMENT, 1L);
        assertThat(desk.issues()).singleElement()
                .satisfies(issue -> assertThat(issue.project()).isEqualTo("MULTI-INVOICE-1, MULTI-INVOICE-2"));
        assertThat(invoices.lines(invoice.getId(), firstProcurement.getId())).extracting(SupplierInvoiceLine::getId)
                .containsExactly(firstInvoiceLine.getId());
        assertThat(invoices.lines(invoice.getId(), secondProcurement.getId())).extracting(SupplierInvoiceLine::getId)
                .containsExactly(secondInvoiceLine.getId());
        assertThat(invoices.projectGroups(invoice.getId())).extracting(group -> group.project().getDesignation())
                .containsExactly("MULTI-INVOICE-1", "MULTI-INVOICE-2");
        assertThat(invoices.invoiceSummary(invoice.getId()).knownTotal()).isEqualByComparingTo("80");
        assertThat(projectCosts.calculate(firstProject.getId(), List.of(firstItem.getId())).totals().get("RUB"))
                .isEqualByComparingTo("20");
        assertThat(projectCosts.calculate(secondProject.getId(), List.of(secondItem.getId())).totals().get("RUB"))
                .isEqualByComparingTo("60");
        assertThat(invoices.search("MULTI-INVOICE-2", null, null, "date", "desc"))
                .extracting(SupplierInvoice::getId).contains(invoice.getId());
        assertThat(invoices.search("MULTI-100", null, null, "date", "desc"))
                .extracting(SupplierInvoice::getId).contains(invoice.getId());
        assertThat(invoices.search("Общий поставщик", null, null, "date", "desc"))
                .extracting(SupplierInvoice::getId).contains(invoice.getId());
        assertThat(invoices.search("", supplier.getId(), secondProject.getId(), "date", "desc"))
                .extracting(SupplierInvoice::getId).containsExactly(invoice.getId());
    }

    @Test
    void globalInvoiceProjectGroupsRemainReadableAfterPersistenceContextCloses() {
        Project project = project("GLOBAL-INVOICE-DETACHED");
        Procurement procurement = procurement(project, supplier("Поставщик глобального счета"));
        ProcurementLine procurementLine = addLine(procurement, item(project, "Позиция глобального счета", "2"), "2");
        SupplierInvoice invoice = invoice(project, procurement, "GLOBAL-DETACHED-100");
        addInvoiceLine(project, procurement, invoice, procurementLine, "2");

        List<InvoiceProjectGroup> groups = invoices.projectGroups(invoice.getId());
        entityManager.clear();

        assertThat(groups).hasSize(1);
        assertThat(groups.getFirst().project().getId()).isEqualTo(project.getId());
        assertThat(groups.getFirst().project().getDesignation()).isEqualTo("GLOBAL-INVOICE-DETACHED");
        assertThat(groups.getFirst().lines().getFirst().getProcurementLine().getProjectItem().getCatalogItem().getName())
                .isEqualTo("Позиция глобального счета");
    }

    @Test
    void invoiceRejectsAnotherSupplierAndUnlinkKeepsOtherProjectLines() {
        Organization supplier = supplier("Поставщик счета");
        Project firstProject = project("UNLINK-1");
        Project secondProject = project("UNLINK-2");
        Procurement firstProcurement = procurement(firstProject, supplier);
        Procurement secondProcurement = procurement(secondProject, supplier);
        ProcurementLine firstLine = addLine(firstProcurement, item(firstProject, "Первая", "1"), "1");
        ProcurementLine secondLine = addLine(secondProcurement, item(secondProject, "Вторая", "1"), "1");
        SupplierInvoice invoice = invoice(firstProject, firstProcurement, "UNLINK-100");
        addInvoiceLine(firstProject, firstProcurement, invoice, firstLine, "1");
        SupplierInvoiceLine retained = addInvoiceLine(secondProject, secondProcurement, invoice, secondLine, "1");

        Project thirdProject = project("UNLINK-3");
        Procurement otherSupplier = procurement(thirdProject, supplier("Другой поставщик"));
        ProcurementLine foreignLine = addLine(otherSupplier, item(thirdProject, "Чужая", "1"), "1");
        assertThatThrownBy(() -> addInvoiceLine(thirdProject, otherSupplier, invoice, foreignLine, "1"))
                .hasMessageContaining("другому поставщику");

        invoices.unlink(firstProject.getId(), firstProcurement.getId(), invoice.getId());

        assertThat(invoiceRepository.existsById(invoice.getId())).isTrue();
        assertThat(invoices.lines(invoice.getId())).extracting(SupplierInvoiceLine::getId).containsExactly(retained.getId());
        assertThat(invoiceRepository.findByProcurementId(firstProcurement.getId())).isEmpty();
        assertThat(invoiceRepository.findByProcurementId(secondProcurement.getId()))
                .extracting(SupplierInvoice::getId).containsExactly(invoice.getId());
    }

    @Test
    void receivedQuantityPreventsInvoiceReductionUnlinkAndFullDelete() {
        Project project = project("INVOICE-RECEIVED-GUARD");
        Procurement procurement = procurement(project, supplier("Поставщик прихода"));
        ProcurementLine procurementLine = addLine(procurement, item(project, "Полученная позиция", "5"), "5");
        SupplierInvoice invoice = invoice(project, procurement, "RECEIVED-100");
        SupplierInvoiceLine invoiceLine = addInvoiceLine(project, procurement, invoice, procurementLine, "5");
        invoices.submitForPayment(project.getId(), procurement.getId(), invoice.getId());
        SupplierDelivery delivery = new SupplierDelivery();
        delivery.setReceivedDate(LocalDate.now());
        SupplierDeliveryLine received = new SupplierDeliveryLine();
        received.setProcurementLine(procurementLine);
        received.setQuantity(new BigDecimal("3"));
        delivery.getLines().add(received);
        delivery.setProcurement(procurement);
        received.setDelivery(delivery);
        received.setSupplierInvoiceLine(invoiceLine);
        entityManager.persist(delivery);
        entityManager.flush();

        assertThatThrownBy(() -> invoices.updateLineQuantity(
                project.getId(), procurement.getId(), invoice.getId(), invoiceLine.getId(), new BigDecimal("2")))
                .hasMessageContaining("ниже уже полученного");
        assertThatThrownBy(() -> invoices.deleteLine(
                project.getId(), procurement.getId(), invoice.getId(), invoiceLine.getId()))
                .hasMessageContaining("ниже уже полученного");
        assertThatThrownBy(() -> invoices.unlink(project.getId(), procurement.getId(), invoice.getId()))
                .hasMessageContaining("ниже уже полученного");
        assertThatThrownBy(() -> invoices.delete(invoice.getId())).hasMessageContaining("приходы");
        assertThat(invoiceRepository.existsById(invoice.getId())).isTrue();
        assertThat(invoiceLineRepository.existsById(invoiceLine.getId())).isTrue();
    }

    @Test
    void fullInvoiceDeleteDoesNotDeleteProcurementLineOrProjectItem() {
        Project project = project("INVOICE-FULL-DELETE");
        Procurement procurement = procurement(project, supplier("Поставщик удаления счета"));
        ProjectItem projectItem = item(project, "Сохраняемая позиция", "2");
        ProcurementLine procurementLine = addLine(procurement, projectItem, "2");
        SupplierInvoice invoice = invoice(project, procurement, "DELETE-100");
        SupplierInvoiceLine invoiceLine = addInvoiceLine(project, procurement, invoice, procurementLine, "2");

        invoices.delete(invoice.getId());

        assertThat(invoiceRepository.existsById(invoice.getId())).isFalse();
        assertThat(invoiceLineRepository.existsById(invoiceLine.getId())).isFalse();
        assertThat(procurements.lines(procurement.getId())).extracting(ProcurementLine::getId)
                .containsExactly(procurementLine.getId());
        assertThat(projectItems.existsById(projectItem.getId())).isTrue();
    }

    @Autowired
    DashboardService dashboard;

    @Test
    void emptyDashboardHasNoProjectsOrWarnings() {
        Dashboard result = dashboard.load(null, 1);
        assertThat(result.projects()).isEmpty();
        assertThat(result.issues()).isEmpty();
        assertThat(result.counts().values()).containsOnly(0L);
    }

    @Test
    void dashboardCountsItemsRequestsAndReceiptsAtTheirOwnGranularity() {
        Project active = project("ACTIVE");
        Project completed = project("COMPLETED");
        completed.setStatus(ProjectStatus.COMPLETED);
        Organization supplier = supplier("A");
        ProjectItem item = item(active, "Valve", "10");
        item(active, "Pipe", "100");
        Procurement order = procurement(active, supplier);
        ProcurementLine line = addLine(order, item, "8");
        procurements.markRfqSent(active.getId(), order.getId());
        SupplierInvoice invoice = invoice(active, order, "123");
        SupplierInvoiceLine billed = addInvoiceLine(active, order, invoice, line, "6");
        invoices.submitForPayment(active.getId(), order.getId(), invoice.getId());
        invoices.confirmPayment(invoice.getId(), LocalDate.now());
        billed.setPlannedDeliveryDate(LocalDate.now().minusDays(3));
        receive(active, order, billed, "4");
        entityManager.flush();
        Dashboard result = dashboard.load(null, 1);
        assertThat(result.projects()).singleElement().satisfies(p -> {
            assertThat(p.designation()).isEqualTo("ACTIVE");
            assertThat(p.percent()).isEqualTo(20);
            assertThat(p.states()).containsEntry(ProcurementStatus.PARTIALLY_RECEIVED, 1).containsEntry(ProcurementStatus.NOT_PLANNED, 1);
        });
        assertThat(result.counts()).containsEntry(Category.OVERDUE, 1L)
                .containsEntry(Category.DEMAND, 2L).containsEntry(Category.WORKSHOP, 0L);
        assertThat(result.issues()).filteredOn(i -> i.category() == Category.OVERDUE).singleElement()
                .satisfies(i -> assertThat(i.reason()).contains("3 дн."));
        receive(active, order, billed, "2");
        ProjectAssembly assembly = new ProjectAssembly();
        assembly.setName("A");
        assembly.setProject(active);
        entityManager.persist(assembly);
        ProjectSubsection subsection = new ProjectSubsection();
        subsection.setProjectAssembly(assembly);
        subsection.setDesignation("S");
        entityManager.persist(subsection);
        ProjectItemAllocation allocation = item.getAllocations().getFirst();
        allocation.setProjectAssembly(assembly);
        allocation.setProjectSubsection(subsection);
        TransferAct act = new TransferAct();
        act.setProject(active);
        act.assignContract(order.getContractLine());
        act.setNumber(1);
        act.setYear(2026);
        act.setDeliveredBy("A");
        act.setReceivedBy("B");
        TransferActItem transfer = new TransferActItem();
        transfer.setTransferAct(act);
        transfer.setProjectItemAllocation(allocation);
        transfer.setQuantity(new BigDecimal("6"));
        act.getItems().add(transfer);
        entityManager.persist(act);
        entityManager.flush();
        assertThat(dashboard.load(null, 1).counts()).containsEntry(Category.OVERDUE, 0L).containsEntry(Category.WORKSHOP, 1L);
        act.setTransferred(true);
        entityManager.flush();
        assertThat(dashboard.load(null, 1).counts()).containsEntry(Category.WORKSHOP, 0L);
        var receipt = deliveries.history(invoice.getId()).getFirst();
        assertThatThrownBy(() -> deliveries.delete(active.getId(), order.getId(), receipt.getId(), receipt.getRevision()))
                .hasMessageContaining("передач");
    }

    @Test
    void registryUsesDashboardCoverageAndKeepsSharedContractProjectsAndReceiptsSeparate() {
        Project first = project("COVER-1");
        Project second = project("COVER-2");
        Project empty = project("COVER-EMPTY");
        var supplier = supplier("Coverage supplier");
        ProjectItem valve = item(first, "Valve", "10");
        item(first, "Pipe", "4");
        item(second, "Shaft", "3");
        Procurement order = procurement(first, supplier);
        var originalLine = entityManager.find(ru.yurch.engflow.model.ContractLine.class, order.getContractLineId());
        var shared = new ru.yurch.engflow.model.ContractLine(originalLine.getContract(), second, 2, LocalDate.now());
        shared.activate();
        entityManager.persist(shared);
        var extraHeader = new ru.yurch.engflow.model.Contract("COVER-B", LocalDate.now(), originalLine.getContract().getCustomer(),
                null, originalLine.getContract().getCreatedById());
        entityManager.persist(extraHeader);
        var extra = new ru.yurch.engflow.model.ContractLine(extraHeader, first, 3, LocalDate.now());
        extra.activate();
        entityManager.persist(extra);
        var emptyLineId = activeLine(empty);
        ProcurementLine line = addLine(order, valve, "10");
        SupplierInvoice invoice = invoice(first, order, "COVER-I");
        SupplierInvoiceLine billed = addInvoiceLine(first, order, invoice, line, "10");
        invoices.submitForPayment(first.getId(), order.getId(), invoice.getId());
        invoices.confirmPayment(invoice.getId(), LocalDate.now());
        receive(first, order, billed, "4");
        entityManager.flush();
        var ids = List.of(first.getId(), second.getId(), empty.getId());
        var registry = dashboard.registryCoverage(ids);
        assertThat(registry.contractLines().get(originalLine.getId())).isEqualTo(new DashboardService.Coverage(2, 20L));
        assertThat(registry.contractLines().get(shared.getId())).isEqualTo(new DashboardService.Coverage(1, 0L));
        assertThat(registry.contractLines().get(extra.getId())).isEqualTo(new DashboardService.Coverage(2, 0L));
        assertThat(registry.contractLines().get(emptyLineId)).isEqualTo(new DashboardService.Coverage(0, null));
        assertThat(registry.projects().get(first.getId())).isEqualTo(new DashboardService.Coverage(4, 10L));
        assertThat(registry.projects().get(empty.getId())).isEqualTo(new DashboardService.Coverage(0, 0L));
        assertThat(dashboard.projectCoverage(false)).filteredOn(p -> p.id() == first.getId()).singleElement()
                .extracting(Dashboard.ProjectRow::percent).isEqualTo(10L);
        receive(first, order, billed, "6");
        entityManager.flush();
        var updated = dashboard.registryCoverage(List.of(first.getId()));
        assertThat(updated.contractLines().get(originalLine.getId()).percent()).isEqualTo(50L);
        assertThat(updated.contractLines().get(extra.getId()).percent()).isZero();
        assertThat(updated.contractLines()).doesNotContainKey(shared.getId());
        // Historical completed lines remain visible without diluting the active-project
        // dashboard aggregate.
        entityManager.createNativeQuery("update contract_lines set status='COMPLETED',completion_date=current_date where id=:id")
                .setParameter("id", extra.getId()).executeUpdate();
        var withHistory = dashboard.registryCoverage(List.of(first.getId()));
        assertThat(withHistory.contractLines().get(extra.getId()).percent()).isZero();
        assertThat(withHistory.projects().get(first.getId())).isEqualTo(new DashboardService.Coverage(2, 50L));
    }

    @Test
    void receiptForSplitInvoiceLineCoversExpiredQuantityWithoutGuessingItsInvoice() {
        Project active = project("SPLIT");
        Procurement order = procurement(active, supplier("B"));
        ProcurementLine line = addLine(order, item(active, "Valve", "10"), "10");
        SupplierInvoice early = invoice(active, order, "A");
        SupplierInvoice late = invoice(active, order, "B");
        SupplierInvoiceLine earlyLine = addInvoiceLine(active, order, early, line, "3");
        SupplierInvoiceLine lateLine = addInvoiceLine(active, order, late, line, "7");
        invoices.submitForPayment(active.getId(), order.getId(), early.getId());
        invoices.submitForPayment(active.getId(), order.getId(), late.getId());
        invoices.confirmPayment(early.getId(), LocalDate.now());
        invoices.confirmPayment(late.getId(), LocalDate.now());
        earlyLine.setPlannedDeliveryDate(LocalDate.now().minusDays(2));
        lateLine.setPlannedDeliveryDate(LocalDate.now().plusDays(1));
        receive(active, order, earlyLine, "3");
        entityManager.flush();
        assertThat(dashboard.load(null, 1).counts()).containsEntry(Category.OVERDUE, 0L);
        lateLine.setPlannedDeliveryDate(LocalDate.now().minusDays(1));
        entityManager.flush();
        assertThat(dashboard.load(Category.OVERDUE, 1).issues()).singleElement()
                .satisfies(issue -> assertThat(issue.reason()).contains("1 дн.", "7"));
    }

    @Test
    void dashboardDemandUsesSubmittedInvoicesRatherThanPlannedOrRequestedQuantity() {
        Project project = project("NOT-ORDERED");
        Procurement order = procurement(project, supplier("Demand supplier"));
        ProcurementLine line = addLine(order, item(project, "Demand item", "10"), "8");
        SupplierInvoice invoice = invoice(project, order, "DEMAND");
        SupplierInvoiceLine billed = addInvoiceLine(project, order, invoice, line, "4");
        entityManager.flush();
        assertThat(dashboard.load(Category.DEMAND, 1).issues()).singleElement()
                .satisfies(issue -> assertThat(issue.reason()).contains("Осталось заказать: 10"));
        invoices.submitForPayment(project.getId(), order.getId(), invoice.getId());
        entityManager.flush();
        assertThat(dashboard.load(Category.DEMAND, 1).issues()).singleElement()
                .satisfies(issue -> assertThat(issue.reason()).contains("Осталось заказать: 6"));
        billed.setQuantity(new BigDecimal("10"));
        entityManager.flush();
        assertThat(dashboard.load(Category.DEMAND, 1).issues()).isEmpty();
        assertThat(Dashboard.Category.values()).hasSize(5);
    }

    private void receive(Project project, Procurement order, SupplierInvoiceLine line, String quantity) {
        SupplierDelivery delivery = new SupplierDelivery();
        delivery.setReceivedDate(LocalDate.now());
        SupplierDeliveryLine received = new SupplierDeliveryLine();
        received.setSupplierInvoiceLine(line);
        received.setQuantity(new BigDecimal(quantity));
        delivery.getLines().add(received);
        deliveries.create(line.getSupplierInvoice().getId(), order.getId(), delivery);
    }

    private Project project(String designation) {
        Project value = new Project();
        value.setDesignation(designation);
        value.setName("Проект");
        return projects.save(value);
    }

    private Organization supplier(String name) {
        Organization value = new Organization();
        value.setName(name);
        value.getRoles().add(OrganizationRole.SUPPLIER);
        return organizations.save(value);
    }

    private ProjectItem item(Project project, String name, String quantity) {
        CatalogItem catalog = new CatalogItem();
        catalog.setName(name);
        catalog.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        catalog = catalogItems.save(catalog);
        ProjectItem item = new ProjectItem();
        item.setProject(project);
        item.setCatalogItem(catalog);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(item);
        allocation.setQuantity(new BigDecimal(quantity));
        item.getAllocations().add(allocation);
        return projectItems.save(item);
    }

    private void relate(ProjectItem item, Organization supplier) {
        ItemSupplier relation = new ItemSupplier();
        relation.setCatalogItem(item.getCatalogItem());
        relation.setSupplier(supplier);
        itemSuppliers.save(relation);
        item.getCatalogItem().getItemSuppliers().add(relation);
    }

    private Procurement procurement(Project project, Organization supplier) {
        Procurement value = new Procurement();
        value.setContractLineId(activeLine(project));
        value.setSupplier(supplier);
        return procurements.create(project.getId(), value);
    }

    private ProcurementLine addLine(Procurement procurement, ProjectItem item, String quantity) {
        ProcurementLine line = new ProcurementLine();
        line.setProjectItem(item);
        line.setRequestedQuantity(new BigDecimal(quantity));
        return procurements.addLine(procurement.getProject().getId(), procurement.getId(), line, true);
    }

    private SupplierInvoice invoice(Project project, Procurement procurement, String number) {
        SupplierInvoice value = new SupplierInvoice();
        value.setInvoiceNumber(number);
        value.setInvoiceDate(LocalDate.now());
        return invoices.create(project.getId(), procurement.getId(), value, null);
    }

    private SupplierInvoiceLine addInvoiceLine(
            Project project,
            Procurement procurement,
            SupplierInvoice invoice,
            ProcurementLine procurementLine,
            String quantity) {
        SupplierInvoiceLine line = new SupplierInvoiceLine();
        line.setProcurementLine(procurementLine);
        line.setQuantity(new BigDecimal(quantity));
        return invoices.addLine(project.getId(), procurement.getId(), invoice.getId(), line);
    }
}
