package ru.yurch.engflow.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.Contract;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.MeasurementUnit;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.service.ProjectCostCalculationService.Selection;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        properties = {
                "spring.datasource.url=jdbc:h2:mem:cost_analysis;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
                "engflow.storage.root=target/test-cost-analysis"})
@ActiveProfiles("test")
@Transactional
@WithMockUser(username = "test-admin", roles = "ADMIN")
class ProjectCostAnalysisTest {

    @Autowired
    EntityManager em;
    @Autowired
    ProjectCostCalculationService costs;
    @Autowired
    ProcurementService orders;
    @Autowired
    SupplierInvoiceService invoices;

    private Project a;
    private Project b;
    private CatalogItem product;
    private ProjectItem aItem;
    private ProjectItem bItem;
    private ContractLine a1;
    private ContractLine a2;
    private ContractLine b1;
    private Procurement poA1;
    private Procurement poA2;
    private Procurement poB1;
    private SupplierInvoice first;
    private SupplierInvoice shared;
    private SupplierInvoice foreign;
    private Organization supplier;

    @BeforeEach
    void fixture() {
        a = project("COST-A");
        b = project("COST-B");
        product = product("CO-ST");
        aItem = item(a, product, "10");
        bItem = item(b, product, "10");
        var customer = org("Покупатель", OrganizationRole.CUSTOMER);
        supplier = org("Поставщик", OrganizationRole.SUPPLIER);
        Long actor = em.createQuery("select min(u.id) from AppUser u", Long.class).getSingleResult();
        var c1 = new Contract("№1", LocalDate.of(2026, 1, 1), customer, null, actor);
        var c2 = new Contract("№2", LocalDate.of(2026, 2, 1), customer, null, actor);
        em.persist(c1);
        em.persist(c2);
        a1 = contract(c1, a, 2);
        a2 = contract(c2, a, 3);
        b1 = contract(c2, b, 1);
        poA1 = order(a1);
        poA2 = order(a2);
        poB1 = order(b1);
        var plA1 = line(poA1, aItem, "20");
        var plA2 = line(poA2, aItem, "30");
        var plB1 = line(poB1, bItem, "10");
        first = invoice(poA1, "Первый", LocalDate.of(2026, 11, 12), "RUB", null);
        bill(first, plA1, "5", "100");
        shared = invoice(poA2, "Общий", LocalDate.of(2026, 12, 12), "RUB", null);
        bill(shared, plA1, "5", "110");
        bill(shared, plA2, "10", "120");
        bill(shared, plB1, "1", "130");
        foreign = invoice(poB1, "Валюта", LocalDate.of(2026, 12, 13), "USD", "90.12345678");
        bill(foreign, plB1, "1", "2");
        em.flush();
        em.clear();
    }

    @Test
    void selectedContractsUseExactBillPricesAndLatestCrossProjectEstimate() {
        var calc = costs.forLines(a.getId(), List.of(a1.getId(), a2.getId()), List.of(aItem.getId(), aItem.getId()));
        var row = calc.items().getFirst();
        assertThat(row.quantity()).isEqualByComparingTo("50");
        assertThat(row.invoicedQuantity()).isEqualByComparingTo("20");
        assertThat(row.pricedQuantity()).isEqualByComparingTo("20");
        assertThat(row.actual().rubles()).isEqualByComparingTo("2250");
        assertThat(row.estimate().totals().get("USD")).isEqualByComparingTo("100");
        assertThat(row.estimate().rubles()).isEqualByComparingTo("9012.345678");
        assertThat(row.latestPrice().invoiceId()).isEqualTo(foreign.getId());
        assertThat(row.invoices()).hasSize(3);
        assertThat(calc.installations()).isEqualTo(5);
        assertThat(calc.actual().incomplete()).isTrue();
        assertThat(calc.actual().missingPrices()).isZero();
        assertThat(calc.actual().missingCoverage()).isEqualTo(2);
        assertThat(calc.estimate().incomplete()).isFalse();
        var estimate = costs.forSelection(List.of(new Selection(a.getId(), null, aItem.getId(), decimal("4"))));
        assertThat(estimate.perInstallation()).isTrue();
        assertThat(estimate.actual().rubles()).isNull();
        assertThat(estimate.estimate().totals().get("USD")).isEqualByComparingTo("8");
    }

    @Test
    void selectionDoesNotCountCrossProductOrInventAllocationForFilteredQuantity() {
        var calc = costs.forSelection(List.of(new Selection(a.getId(), a1.getId(), aItem.getId(), decimal("20")),
                new Selection(b.getId(), b1.getId(), bItem.getId(), decimal("10"))));
        var row = calc.items().getFirst();
        assertThat(calc.items()).hasSize(1);
        assertThat(row.contexts()).hasSize(2);
        assertThat(row.invoicedQuantity()).isEqualByComparingTo("12");
        assertThat(row.actual().rubles()).isEqualByComparingTo("1360.24691356");
        assertThat(calc.installations()).isEqualTo(3);
        var partial = costs.forSelection(List.of(new Selection(a.getId(), a1.getId(), aItem.getId(), decimal("6"))));
        assertThat(partial.ambiguousAllocation()).isTrue();
        assertThat(partial.actual().rubles()).isNull();
        assertThat(partial.estimate().totals().get("USD")).isEqualByComparingTo("12");
        assertThatThrownBy(() -> costs.forSelection(List.of(new Selection(a.getId(), b1.getId(), aItem.getId(), decimal("1")))))
                .hasMessageContaining("другого проекта");
    }

    @Test
    void invoiceTotalsAndRegistryMatchAllocationAndWeightedInstallationCount() {
        var selected = costs.forInvoices(List.of(shared.getId(), first.getId(), shared.getId()));
        assertThat(selected.invoiceCount()).isEqualTo(2);
        assertThat(selected.groups()).hasSize(3);
        assertThat(selected.total().rubles()).isEqualByComparingTo("2380");
        assertThat(selected.groups().stream().mapToInt(g -> g.sources().size()).sum()).isEqualTo(4);
        var projects = costs.forProjects(List.of(a.getId(), b.getId()));
        var p = projects.get(a.getId());
        assertThat(p.contracts()).hasSize(2);
        assertThat(p.installations()).isEqualTo(5);
        assertThat(p.total().rubles()).isEqualByComparingTo("2250");
        assertThat(p.perInstallationRubles()).isEqualByComparingTo("450");
        assertThat(p.contracts().stream().filter(c -> c.contractLineId().equals(a1.getId())).findFirst().orElseThrow()
                .perInstallationRubles()).isEqualByComparingTo("525");
        var noBills = project("COST-EMPTY");
        em.flush();
        assertThat(costs.forProjects(List.of(noBills.getId())).get(noBills.getId()).total().rubles()).isNull();
    }

    @Test
    void missingPriceAndMissingRateAreVisibleAndHistoryOrderingUsesInvoiceDate() {
        var noPrice = item(em.find(Project.class, a.getId()), product("No prior price"), "2");
        var missingRate = invoice(poB1, "Без курса", LocalDate.of(2026, 12, 14), "EUR", null);
        var procurementLine = em.createQuery("select l from ProcurementLine l where l.procurement.id=:id", ProcurementLine.class)
                .setParameter("id", poB1.getId()).getSingleResult();
        bill(missingRate, procurementLine, "1", "4");
        var sameDate = invoice(poB1, "Совпадение даты", LocalDate.of(2026, 12, 14), "EUR", null);
        bill(sameDate, procurementLine, "1", "5");
        em.flush();
        assertThat(costs.priceHistory(product.getId()).getFirst().invoiceId()).isEqualTo(sameDate.getId());
        var calc = costs.forLines(a.getId(), List.of(a1.getId()), List.of(aItem.getId(), noPrice.getId()));
        assertThat(calc.estimate().totals()).containsKey("EUR");
        assertThat(calc.estimate().rubles()).isNull();
        assertThat(calc.estimate().missingRates()).isOne();
        assertThat(calc.estimate().missingPrices()).isOne();
        assertThat(calc.estimate().incomplete()).isTrue();
        var invoiceCost = costs.forInvoices(List.of(missingRate.getId(), first.getId()));
        assertThat(invoiceCost.total().rubles()).isEqualByComparingTo("500");
        assertThat(invoiceCost.total().totals().get("EUR")).isEqualByComparingTo("4");
        assertThat(invoiceCost.total().missingRates()).isOne();
    }

    @Test
    void chartHistoryKeepsSourcesAndUsesThePreviousComparablePrice() {
        var line = em.createQuery("select l from ProcurementLine l where l.procurement.id=:id", ProcurementLine.class)
                .setParameter("id", poB1.getId()).getSingleResult();
        var withoutRate = invoice(poB1, "EUR без курса", LocalDate.of(2026, 12, 14), "EUR", null);
        bill(withoutRate, line, "1", "3");
        var newest = invoice(poB1, "USD без курса", LocalDate.of(2026, 12, 15), "USD", null);
        bill(newest, line, "1", "4");
        em.flush();
        var history = costs.priceHistory(product.getId());
        assertThat(history.getFirst().supplierId()).isEqualTo(supplier.getId());
        assertThat(history.get(0).unitPriceRubles()).isNull();
        assertThat(history.get(1).unitPriceRubles()).isNull();
        assertThat(history.get(2).unitPriceRubles()).isEqualByComparingTo("180.24691356");
        assertThat(history.stream().filter(p -> p.invoiceId().equals(shared.getId())).count()).isEqualTo(3);
        assertThat(costs.priceChangePercent(history)).isEqualByComparingTo("100");
        assertThat(costs.priceChangePercent(history.subList(0, 2))).isNull();
    }

    private Project project(String designation) {
        var p = new Project();
        p.setDesignation(designation);
        p.setName("Испытание стоимости");
        em.persist(p);
        return p;
    }

    private CatalogItem product(String name) {
        var p = new CatalogItem();
        p.setDesignation(name);
        p.setName(name);
        p.setMeasurementUnit(em.createQuery("select u from MeasurementUnit u where u.name='шт.'", MeasurementUnit.class)
                .getSingleResult());
        em.persist(p);
        return p;
    }

    private ProjectItem item(Project project, CatalogItem product, String qty) {
        var item = new ProjectItem();
        item.setProject(project);
        item.setCatalogItem(product);
        var a = new ProjectItemAllocation();
        a.setProjectItem(item);
        a.setQuantity(decimal(qty));
        item.getAllocations().add(a);
        em.persist(item);
        return item;
    }

    private Organization org(String name, OrganizationRole role) {
        var o = new Organization();
        o.setName(name);
        o.getRoles().add(role);
        em.persist(o);
        return o;
    }

    private ContractLine contract(Contract header, Project project, int count) {
        var line = new ContractLine(header, project, count, LocalDate.of(2027, 1, 1));
        line.activate();
        em.persist(line);
        return line;
    }

    private Procurement order(ContractLine c) {
        var po = new Procurement();
        po.setSupplier(supplier);
        po.assignContract(c);
        em.flush();
        return orders.create(c.getProject().getId(), po);
    }

    private ProcurementLine line(Procurement p, ProjectItem item, String qty) {
        var row = new ProcurementLine();
        row.setProjectItem(item);
        row.setRequestedQuantity(decimal(qty));
        return orders.addLine(p.getProject().getId(), p.getId(), row, true);
    }

    private SupplierInvoice invoice(Procurement p, String number, LocalDate date, String currency, String rate) {
        var i = new SupplierInvoice();
        i.setInvoiceNumber(number);
        i.setInvoiceDate(date);
        i.setCurrencyCode(currency);
        if (rate != null) {
            i.setExchangeRate(decimal(rate));
            i.setExchangeRateDate(date);
        }
        return invoices.create(p.getProject().getId(), p.getId(), i, null);
    }

    private void bill(SupplierInvoice i, ProcurementLine row, String qty, String price) {
        var line = new SupplierInvoiceLine();
        line.setProcurementLine(row);
        line.setQuantity(decimal(qty));
        line.setUnitPrice(price == null ? null : decimal(price));
        var po = row.getProcurement();
        invoices.addLine(po.getProject().getId(), po.getId(), i.getId(), line);
    }

    private static BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }
}
