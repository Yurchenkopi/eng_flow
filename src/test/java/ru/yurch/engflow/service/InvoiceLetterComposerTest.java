package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.access.AccessDeniedException;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.MeasurementUnit;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;
import ru.yurch.engflow.repository.SupplierInvoiceRepository;
import ru.yurch.engflow.security.AccessService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class InvoiceLetterComposerTest {

    @TempDir
    Path root;

    private final SupplierInvoiceRepository invoices = mock(SupplierInvoiceRepository.class);
    private final SupplierInvoiceLineRepository allocations = mock(SupplierInvoiceLineRepository.class);
    private final AccessService access = mock(AccessService.class);
    private final LocalDate date = LocalDate.of(2026, 12, 25);
    private final List<SupplierInvoiceLine> rows = new ArrayList<>();
    private FileStorageService storage;
    private InvoiceMailFiles files;
    private InvoiceLetterComposer composer;

    @BeforeEach
    void init() {
        storage = new FileStorageService(root.toString(), root.resolve("legacy").toString());
        files = new InvoiceMailFiles(access, invoices, storage, 1024);
        composer = new InvoiceLetterComposer(allocations, files);
    }

    private SupplierInvoice invoice(long id, String supplier, String number) {
        var organization = new Organization();
        organization.setName("Полное наименование " + supplier);
        organization.setShortName(supplier);
        var invoice = new SupplierInvoice();
        invoice.setId(id);
        invoice.setSupplier(organization);
        invoice.setInvoiceDate(date);
        invoice.setInvoiceNumber(number);
        invoice.setFileOriginalName("Счёт " + number + ".pdf");
        invoice.setFileStorageName("original-" + id + ".pdf");
        invoice.setFileContentType("application/pdf");
        when(access.invoice(id)).thenReturn(true);
        when(invoices.findWithSupplierById(id)).thenReturn(Optional.of(invoice));
        return invoice;
    }

    private Project project(long id, String code) {
        var project = new Project();
        project.setId(id);
        project.setDesignation(code);
        return project;
    }

    private void row(SupplierInvoice invoice, Project project, long itemId, String name, String quantity, String unit) {
        var item = new CatalogItem();
        item.setId(itemId);
        item.setDesignation("KD-" + itemId);
        item.setName(name);
        var measure = new MeasurementUnit();
        measure.setName(unit);
        item.setMeasurementUnit(measure);
        var assigned = new ProjectItem();
        assigned.setCatalogItem(item);
        var procurement = new Procurement();
        procurement.setProject(project);
        procurement.setContractLineId((long) rows.size() + 1);
        var selected = new ProcurementLine();
        selected.setProjectItem(assigned);
        selected.setProcurement(procurement);
        selected.setRequestedQuantity(new BigDecimal("999"));
        var billLine = new SupplierInvoiceLine();
        billLine.setProcurementLine(selected);
        billLine.setSupplierInvoice(invoice);
        billLine.setQuantity(new BigDecimal(quantity));
        rows.add(billLine);
    }

    @Test
    void oneProjectHasOnlySubjectForSingleOrSeveralInvoices() {
        var a = invoice(1, "Криосистемы", "1284");
        var b = invoice(2, "Камоцци", "570");
        var p = project(100, "ИТ123.00.00.000");
        row(a, p, 3, "Патрубок", "38.0000", "шт.");
        when(allocations.findForInvoices(Set.of(1L))).thenReturn(List.copyOf(rows));
        var one = composer.compose(List.of(1L));
        assertThat(one.subject()).isEqualTo("ИТ123 СЧЕТА");
        assertThat(one.body()).isEmpty();
        assertThat(composer.html(one.body(), null)).isEmpty();
        row(b, p, 3, "Патрубок", "2", "шт.");
        when(allocations.findForInvoices(Set.of(1L, 2L))).thenReturn(rows);
        var several = composer.compose(List.of(2L, 1L, 1L));
        assertThat(several.subject()).isEqualTo("ИТ123 СЧЕТА");
        assertThat(several.body()).isEmpty();
        assertThat(several.bills()).extracting(InvoiceLetterComposer.Bill::id).containsExactly(1L, 2L);
        assertThat(several.projectIds()).containsExactly(100L);
    }

    @Test
    void multipleOrdinaryProjectsAreGroupedWithoutTablesOrPositionLists() {
        var a = invoice(1, "Криосистемы", "1284");
        var b = invoice(2, "Камоцци", "570");
        var c = invoice(3, "ФлюидЛайн", "984");
        var p1 = project(1, "ИТ123");
        var p2 = project(2, "ИТ235");
        row(a, p1, 3, "Патрубок", "2", "шт.");
        row(b, p1, 4, "Болт", "6", "шт.");
        row(c, p2, 5, "Рукав", "15.0", "м");
        when(allocations.findForInvoices(Set.of(1L, 2L, 3L))).thenReturn(rows);
        var result = composer.compose(List.of(3L, 2L, 1L));
        assertThat(result.subject()).isEqualTo("ИТ123 ИТ235 СЧЕТА");
        assertThat(result.body()).isEqualTo("ИТ123\n• Криосистемы — счёт № 1284 от 25.12.2026\n• Камоцци — счёт № 570 от 25.12.2026"
                + "\n\nИТ235\n• ФлюидЛайн — счёт № 984 от 25.12.2026");
        assertThat(composer.html(result.body(), "")).doesNotContain("<table", "KD-", "Патрубок");
    }

    @Test
    void interprojectInvoicesAggregateOnlyTheirBilledQuantitiesByProjectAndCatalogItem() {
        var a = invoice(1, "Криосистемы", "1284");
        var p1 = project(1, "ИТ123");
        var p2 = project(2, "ИТ235.00.00.000");
        row(a, p1, 11, "Патрубок", "4", "шт.");
        row(a, p2, 11, "Патрубок", "5", "шт.");
        row(a, p2, 11, "Патрубок", "1.0000", "шт.");
        row(a, p2, 12, "Лента", "1.2750", "м");
        when(allocations.findForInvoices(Set.of(1L))).thenReturn(List.copyOf(rows));
        var result = composer.compose(List.of(1L));
        assertThat(result.subject()).isEqualTo("ИТ123 ИТ235 СЧЕТА");
        assertThat(result.body()).contains("ИТ123\tKD-11\tПатрубок\t4 шт.", "ИТ235\tKD-11\tПатрубок\t6 шт.", "ИТ235\tKD-12\tЛента\t1,275 м")
                .doesNotContain("999", "6,0000");
        var rich = composer.html(result.body(), "");
        assertThat(rich).containsOnlyOnce("<table ").containsOnlyOnce("Криосистемы").contains("<thead>", "<tbody>", ">6 шт.</td>");
        var b = invoice(2, "Второй", "99");
        row(b, p1, 11, "Патрубок", "10", "шт.");
        row(b, p2, 11, "Патрубок", "11", "шт.");
        var c = invoice(3, "Третий", "10");
        row(c, p1, 11, "Патрубок", "100", "шт.");
        when(allocations.findForInvoices(Set.of(1L, 2L, 3L))).thenReturn(rows);
        String mixed = composer.html(composer.compose(List.of(1L, 1L, 2L, 3L)).body(), "");
        assertThat(mixed.split("<table ", -1)).hasSize(3);
        assertThat(mixed).containsOnlyOnce("Криосистемы").containsOnlyOnce("Второй").containsOnlyOnce("Третий")
                .contains(">10 шт.</td>", ">11 шт.</td>").doesNotContain(">100 шт.</td>");
    }

    @Test
    void textAndSignatureAreEscapedAndEditedTableRemainsEditable() {
        String body = "Примечание: <b>текст</b>\n\nПроект\tКод\tНазвание\tКол-во\nИТ123\tА\tА & Б\t4 шт.";
        String signature = "Ведущий инженер\nПавел";
        var rich = composer.html(body, signature);
        assertThat(rich).contains("&lt;b&gt;текст&lt;/b&gt;", ">Название</th>", ">А &amp; Б</td>", "Ведущий инженер<br>Павел")
                .doesNotContain("<b>");
        assertThat(composer.plain(body, signature)).isEqualTo(body + "\n\n" + signature);
        assertThat(composer.plain("", signature)).isEqualTo(signature);
        assertThat(composer.plain("", null)).isEmpty();
    }

    @Test
    void collisionDoesNotCollapseTwoDistinctProjects() {
        var a = invoice(1, "А", "1");
        row(a, project(1, "ИТ123.00.00.000"), 8, "Болт", "4", "шт.");
        row(a, project(2, "ИТ123.01.00.000"), 8, "Болт", "6", "шт.");
        when(allocations.findForInvoices(Set.of(1L))).thenReturn(rows);
        var result = composer.compose(List.of(1L));
        assertThat(result.subject()).isEqualTo("ИТ123.00.00.000 ИТ123.01.00.000 СЧЕТА");
        assertThat(result.body()).contains("ИТ123.00.00.000\tKD-8", "ИТ123.01.00.000\tKD-8");
    }

    @Test
    void originalBytesAndMetadataAreUsedAndDuplicateAttachmentIsNotCopied() throws Exception {
        var a = invoice(1, "А", "10");
        var b = invoice(2, "Б", "11");
        b.setFileStorageName(a.getFileStorageName());
        b.setPaymentSubmittedDate(date);
        byte[] pdf = {37, 80, 68, 70};
        Files.write(root.resolve(a.getFileStorageName()), pdf);
        var p = project(10, "Особый.код");
        row(a, p, 7, "Кольцо", "1", "шт.");
        row(b, p, 7, "Кольцо", "1", "шт.");
        when(allocations.findForInvoices(Set.of(1L, 2L))).thenReturn(rows);
        var bill = composer.compose(List.of(1L, 2L)).bills().get(1);
        assertThat(bill.available()).isTrue();
        assertThat(bill.repeat()).isTrue();
        assertThat(bill.size()).isEqualTo(4L);
        assertThat(bill.filename()).isEqualTo("Счёт 10.pdf");
        var attachments = composer.attachments(List.of(1L, 1L, 2L));
        assertThat(attachments).hasSize(1);
        assertThat(attachments.getFirst().data()).isEqualTo(pdf);
        assertThat(attachments.getFirst().filename()).isEqualTo("Счёт 10.pdf");
        assertThat(files.document(1).resource().getContentAsByteArray()).isEqualTo(pdf);
        assertThat(files.document(1).contentType()).isEqualTo("application/pdf");
        try (var tree = Files.list(root)) {
            assertThat(tree.toList()).hasSize(1);
        }
    }

    @Test
    void missingPreviouslyAvailableFilePreventsSendingIncompleteBatch() throws Exception {
        var a = invoice(1, "А", "10");
        var b = invoice(2, "Б", "11");
        var p = project(10, "ИТ235");
        row(a, p, 7, "Кольцо", "1", "шт.");
        row(b, p, 7, "Кольцо", "1", "шт.");
        when(allocations.findForInvoices(Set.of(1L, 2L))).thenReturn(rows);
        Files.write(root.resolve(a.getFileStorageName()), new byte[]{1});
        Files.write(root.resolve(b.getFileStorageName()), new byte[]{2});
        assertThat(composer.compose(List.of(1L, 2L)).bills()).allMatch(InvoiceLetterComposer.Bill::available);
        Files.delete(root.resolve(b.getFileStorageName()));
        assertThat(composer.compose(List.of(1L, 2L)).bills().get(1).available()).isFalse();
        assertThatThrownBy(() -> composer.attachments(List.of(1L, 2L)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("11");
    }

    @Test
    void fileFromUnpermittedInvoicePreventsReadingEveryOriginal() {
        when(access.invoice(1L)).thenReturn(true);
        when(access.invoice(2L)).thenReturn(false);
        assertThatThrownBy(() -> composer.compose(List.of(1L, 2L))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> composer.attachments(List.of(1L, 2L))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> files.document(2)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(invoices, allocations);
    }

    @Test
    void sizeCapRejectsWithoutPartialResult() throws Exception {
        var a = invoice(1, "А", "10");
        Files.write(root.resolve(a.getFileStorageName()), new byte[1025]);
        assertThatThrownBy(() -> composer.attachments(List.of(1L))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("слишком велики");
    }
}
