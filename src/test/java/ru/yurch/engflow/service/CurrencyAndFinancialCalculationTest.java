package ru.yurch.engflow.service;

import java.math.BigDecimal;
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
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.SupplierDelivery;
import ru.yurch.engflow.model.SupplierDeliveryLine;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.repository.CatalogItemRepository;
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
        properties = {
                "engflow.storage.root=target/test-storage-currency",
                "spring.datasource.url=jdbc:h2:mem:eng_flow_currency;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"})
class CurrencyAndFinancialCalculationTest {

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager contractManager;

    @Autowired
    SupplierInvoiceService invoices;
    @Autowired
    ProcurementService procurements;
    @Autowired
    SupplierDeliveryService deliveries;
    @Autowired
    ProjectCostCalculationService projectCosts;
    @Autowired
    ProjectRepository projects;
    @Autowired
    OrganizationRepository organizations;
    @Autowired
    CatalogItemRepository catalogItems;
    @Autowired
    ProjectItemRepository projectItems;
    @Autowired
    MeasurementUnitRepository units;
    @Autowired
    JdbcTemplate jdbc;

    @Test
    void invoiceCurrencyDefaultsNormalizesAndValidatesIsoCodes() {
        Project project = project("CUR-1");
        Procurement procurement = procurement(project, "Поставщик валют");

        assertThat(invoice(project, procurement, "1", null).getCurrencyCode()).isEqualTo("RUB");
        assertThat(invoice(project, procurement, "2", "usd").getCurrencyCode()).isEqualTo("USD");
        assertThat(invoice(project, procurement, "3", "EUR").getCurrencyCode()).isEqualTo("EUR");
        assertThat(invoice(project, procurement, "4", "CNY").getCurrencyCode()).isEqualTo("CNY");
        assertThatThrownBy(() -> invoice(project, procurement, "5", "not-a-currency"))
                .hasMessageContaining("ISO 4217");
    }

    @Test
    void migrationColumnIsRequiredAndDefaultsRawExistingRowsToRub() {
        Project project = project("CUR-MIGRATION");
        Procurement procurement = procurement(project, "Migration supplier");
        jdbc.update("INSERT INTO supplier_invoices "
                + "(supplier_id, invoice_number, invoice_date, created_at, updated_at) "
                + "VALUES (?, 'legacy', CURRENT_DATE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)", procurement.getSupplier().getId());

        assertThat(jdbc.queryForObject(
                "SELECT currency_code FROM supplier_invoices WHERE invoice_number='legacy'", String.class)).isEqualTo("RUB");
        assertThatThrownBy(() -> jdbc.update("UPDATE supplier_invoices SET currency_code=NULL WHERE invoice_number='legacy'"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void changingCurrencyDoesNotConvertExistingUnitPrice() {
        Project project = project("CUR-2");
        Procurement procurement = procurement(project, "Поставщик USD");
        ProjectItem item = item(project, "Изделие", "4");
        ProcurementLine procurementLine = procurementLine(procurement, item, "4");
        SupplierInvoice invoice = invoice(project, procurement, "10", "USD");
        SupplierInvoiceLine line = invoiceLine(project, procurement, invoice, procurementLine, "4", "100");

        SupplierInvoice edited = new SupplierInvoice();
        edited.setInvoiceNumber(invoice.getInvoiceNumber());
        edited.setInvoiceDate(invoice.getInvoiceDate());
        edited.setCurrencyCode("rub");
        invoices.update(project.getId(), procurement.getId(), invoice.getId(), edited, null);

        assertThat(invoices.find(project.getId(), procurement.getId(), invoice.getId()).getCurrencyCode()).isEqualTo("RUB");
        assertThat(invoices.lines(invoice.getId()).getFirst().getUnitPrice()).isEqualByComparingTo(line.getUnitPrice());
    }

    @Test
    void invoiceTotalsAreComputedAndRecalculatedWithoutTreatingMissingPriceAsZero() {
        Project project = project("TOTAL-1");
        Procurement procurement = procurement(project, "Поставщик итогов");
        ProcurementLine first = procurementLine(procurement, item(project, "A", "4"), "4");
        ProcurementLine second = procurementLine(procurement, item(project, "B", "2"), "2");
        SupplierInvoice invoice = invoice(project, procurement, "20", "RUB");
        SupplierInvoiceLine priced = invoiceLine(project, procurement, invoice, first, "4", "1250");
        SupplierInvoiceLine missing = invoiceLine(project, procurement, invoice, second, "2", null);

        assertThat(priced.getLineTotal()).isEqualByComparingTo("5000");
        assertThat(missing.getLineTotal()).isNull();
        assertThat(invoices.invoiceSummary(invoice.getId()).knownTotal()).isEqualByComparingTo("5000");
        assertThat(invoices.invoiceSummary(invoice.getId()).missingPriceLines()).isEqualTo(1);

        SupplierInvoiceLine edited = lineValue("2", "300");
        invoices.updateLine(project.getId(), procurement.getId(), invoice.getId(), missing.getId(), edited);
        assertThat(invoices.invoiceSummary(invoice.getId()).knownTotal()).isEqualByComparingTo("5600");
        assertThat(invoices.invoiceSummary(invoice.getId()).complete()).isTrue();

        invoices.deleteLine(project.getId(), procurement.getId(), invoice.getId(), priced.getId());
        assertThat(invoices.invoiceSummary(invoice.getId()).knownTotal()).isEqualByComparingTo("600");
    }

    @Test
    void procurementAndProjectTotalsKeepCurrenciesSeparateAndIgnoreDeliveries() {
        Project project = project("MULTI-1");
        ProjectItem mixed = item(project, "Смешанная позиция", "12");
        ProjectItem euro = item(project, "Европейская позиция", "2");
        ProjectItem yuan = item(project, "Китайская позиция", "2");
        ProjectItem noInvoices = item(project, "Без счета", "1");
        Procurement procurement = procurement(project, "Multi supplier");
        ProcurementLine mixedLine = procurementLine(procurement, mixed, "12");
        ProcurementLine euroLine = procurementLine(procurement, euro, "2");
        ProcurementLine yuanLine = procurementLine(procurement, yuan, "2");

        SupplierInvoice usd = invoice(project, procurement, "USD-1", "USD");
        invoiceLine(project, procurement, usd, mixedLine, "4", "100");
        SupplierInvoice rub = invoice(project, procurement, "RUB-1", "RUB");
        invoiceLine(project, procurement, rub, mixedLine, "6", "9000");
        invoiceLine(project, procurement, invoice(project, procurement, "RUB-2", "RUB"), mixedLine, "2", "8000");
        SupplierInvoice eur = invoice(project, procurement, "EUR-1", "EUR");
        invoiceLine(project, procurement, eur, euroLine, "2", "300");
        SupplierInvoice cny = invoice(project, procurement, "CNY-1", "CNY");
        invoiceLine(project, procurement, cny, yuanLine, "1", "200");
        invoiceLine(project, procurement, invoice(project, procurement, "CNY-2", "CNY"), yuanLine, "1", null);

        ProcurementFinancialSummary procurementTotal = invoices.financialSummary(procurement.getId());
        assertTotals(procurementTotal.totals(), Map.of("USD", "400", "RUB", "70000", "EUR", "600", "CNY", "200"));
        assertThat(procurementTotal.missingPriceLines()).isEqualTo(1);

        invoices.submitForPayment(project.getId(), procurement.getId(), usd.getId());
        SupplierDelivery delivery = new SupplierDelivery();
        delivery.setReceivedDate(LocalDate.now());
        SupplierDeliveryLine received = new SupplierDeliveryLine();
        invoices.confirmPayment(usd.getId(), LocalDate.now());
        received.setSupplierInvoiceLine(invoices.lines(usd.getId()).stream()
                .filter(l -> l.getProcurementLine().getId().equals(mixedLine.getId())).findFirst().orElseThrow());
        received.setQuantity(new BigDecimal("2"));
        delivery.getLines().add(received);
        deliveries.create(usd.getId(), null, delivery);
        assertTotals(invoices.financialSummary(procurement.getId()).totals(),
                Map.of("USD", "400", "RUB", "70000", "EUR", "600", "CNY", "200"));

        Project otherProject = project("MULTI-OTHER");
        Procurement otherProcurement = procurement(otherProject, "Other project supplier");
        ProcurementLine otherLine = procurementLine(otherProcurement, item(otherProject, "Чужая позиция", "1"), "1");
        invoiceLine(otherProject, otherProcurement, invoice(otherProject, otherProcurement, "OTHER", "RUB"), otherLine, "1",
                "999999");

        ProjectCostCalculation cost = projectCosts.calculate(project.getId(),
                List.of(mixed.getId(), euro.getId(), yuan.getId(), noInvoices.getId()));
        assertTotals(cost.totals(), Map.of("USD", "400", "RUB", "70000", "EUR", "600", "CNY", "200"));
        assertThat(cost.missingPriceLines()).isEqualTo(1);
        assertThat(cost.incompleteItemCount()).isEqualTo(2);
        ProjectCostCalculation.ItemCost mixedCost = cost.items().stream()
                .filter(value -> value.projectItemId().equals(mixed.getId())).findFirst().orElseThrow();
        assertTotals(mixedCost.totals(), Map.of("USD", "400", "RUB", "70000"));
    }

    @Test
    void moneyFormattingIsCentralizedAndUsesCurrencyFallback() {
        MoneyFormatter formatter = new MoneyFormatter();
        assertThat(formatter.format(new BigDecimal("125400"), "RUB")).isEqualTo("125 400,00 ₽");
        assertThat(formatter.format(new BigDecimal("1250"), "USD")).isEqualTo("1 250,00 $");
        assertThat(formatter.format(new BigDecimal("980"), "EUR")).isEqualTo("980,00 €");
        assertThat(formatter.format(new BigDecimal("12600"), "CNY")).isEqualTo("12 600,00 ¥");
        assertThat(formatter.format(new BigDecimal("1250"), "CHF")).contains("1 250,00");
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

    private Procurement procurement(Project project, String supplierName) {
        Procurement value = new Procurement();
        value.assignContract(ru.yurch.engflow.TestContract.active(contractManager, project));
        value.setSupplier(supplier(supplierName));
        return procurements.create(project.getId(), value);
    }

    private ProjectItem item(Project project, String name, String quantity) {
        CatalogItem catalog = new CatalogItem();
        catalog.setName(name);
        catalog.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        catalog = catalogItems.save(catalog);
        ProjectItem result = new ProjectItem();
        result.setProject(project);
        result.setCatalogItem(catalog);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(result);
        allocation.setQuantity(new BigDecimal(quantity));
        result.getAllocations().add(allocation);
        return projectItems.save(result);
    }

    private ProcurementLine procurementLine(Procurement procurement, ProjectItem item, String quantity) {
        ProcurementLine line = new ProcurementLine();
        line.setProjectItem(item);
        line.setRequestedQuantity(new BigDecimal(quantity));
        return procurements.addLine(procurement.getProject().getId(), procurement.getId(), line, true);
    }

    private SupplierInvoice invoice(Project project, Procurement procurement, String number, String currency) {
        SupplierInvoice value = new SupplierInvoice();
        value.setInvoiceNumber(number);
        value.setInvoiceDate(LocalDate.now());
        value.setCurrencyCode(currency);
        return invoices.create(project.getId(), procurement.getId(), value, null);
    }

    private SupplierInvoiceLine invoiceLine(
            Project project,
            Procurement procurement,
            SupplierInvoice invoice,
            ProcurementLine procurementLine,
            String quantity,
            String price) {
        SupplierInvoiceLine value = lineValue(quantity, price);
        value.setProcurementLine(procurementLine);
        return invoices.addLine(project.getId(), procurement.getId(), invoice.getId(), value);
    }

    private SupplierInvoiceLine lineValue(String quantity, String price) {
        SupplierInvoiceLine value = new SupplierInvoiceLine();
        value.setQuantity(new BigDecimal(quantity));
        value.setUnitPrice(price == null ? null : new BigDecimal(price));
        return value;
    }

    private void assertTotals(Map<String, BigDecimal> actual, Map<String, String> expected) {
        assertThat(actual).hasSize(expected.size());
        expected.forEach((currency, value) -> assertThat(actual.get(currency)).isEqualByComparingTo(value));
    }
}
