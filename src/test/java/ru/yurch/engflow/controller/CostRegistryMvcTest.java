package ru.yurch.engflow.controller;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.TestContract;
import ru.yurch.engflow.model.AppUser;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.repository.CatalogItemRepository;
import ru.yurch.engflow.repository.MeasurementUnitRepository;
import ru.yurch.engflow.repository.OrganizationRepository;
import ru.yurch.engflow.repository.ProjectItemRepository;
import ru.yurch.engflow.repository.ProjectRepository;
import ru.yurch.engflow.service.ProcurementService;
import ru.yurch.engflow.service.ProjectCostCalculation;
import ru.yurch.engflow.service.SupplierInvoiceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(
        properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_cost_ui;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@org.springframework.security.test.context.support.WithMockUser(username = "test-admin", roles = "ADMIN")
class CostRegistryMvcTest {

    @Autowired
    WebApplicationContext context;
    @Autowired
    ProjectRepository projects;
    @Autowired
    OrganizationRepository organizations;
    @Autowired
    CatalogItemRepository catalog;
    @Autowired
    ProjectItemRepository items;
    @Autowired
    MeasurementUnitRepository units;
    @Autowired
    ProcurementService orders;
    @Autowired
    SupplierInvoiceService invoices;
    @Autowired
    TransactionTemplate tx;
    @PersistenceContext
    EntityManager em;

    @Test
    void invoiceSelectionRegistryHistoryAndWorkbookUseTheSameReadOnlyCalculation() throws Exception {
        Project first = project("COST-REG-1");
        Project second = project("COST-REG-2");
        Organization supplier = new Organization();
        supplier.setName("Supplier stage54");
        supplier.getRoles().add(OrganizationRole.SUPPLIER);
        supplier = organizations.save(supplier);
        CatalogItem product = new CatalogItem();
        product.setName("Cost sample");
        product.setDesignation("CST54");
        product.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        product = catalog.save(product);
        Procurement a = order(first, supplier);
        Procurement b = order(second, supplier);
        ProcurementLine al = line(first, product, a);
        ProcurementLine bl = line(second, product, b);
        SupplierInvoice shared = invoice(a, "CST-OLD", LocalDate.of(2026, 11, 1));
        bill(a, al, shared, "2", "100");
        bill(b, bl, shared, "1", "70");
        SupplierInvoice next = invoice(a, "CST-LATEST", LocalDate.of(2026, 12, 1));
        bill(a, al, next, "1", "120");
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .alwaysDo(result -> org.springframework.security.core.context.SecurityContextHolder.setContext(
                        org.springframework.security.test.context.TestSecurityContextHolder.getContext()))
                .build();
        var selection = new String[]{shared.getId().toString(), next.getId().toString(), shared.getId().toString()};
        var registry = mvc.perform(get("/invoices")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(registry).contains("formaction=\"/invoices/cost\"", "Рассчитать стоимость");
        var result = mvc.perform(get("/invoices/cost").param("invoiceIds", selection)).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).contains("CST54", "COST-REG-1", "COST-REG-2", "Выбрано счетов: 2");
        var value = (ProjectCostCalculation.InvoiceCosts) result.getModelAndView().getModel().get("cost");
        assertThat(value.invoiceCount()).isEqualTo(2);
        assertThat(value.total().rubles()).isEqualByComparingTo("390");
        assertThat(value.groups()).hasSize(2);
        byte[] file = mvc.perform(get("/invoices/cost.xlsx").param("invoiceIds", selection))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            var sheet = wb.getSheetAt(0);
            var firstData = sheet.getRow(4);
            assertThat(firstData.getCell(7).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(firstData.getCell(9).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(sheet.getRow(sheet.getLastRowNum()).getCell(14).getNumericCellValue()).isEqualTo(390);
        }
        var renderedProjects = mvc.perform(get("/projects")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(renderedProjects).contains("data-project-cost-toggle", "По счетам", "На 1 уст.", "project-contract-group", "Установок")
                .doesNotContain("project-cost-table", ">По договорам<");
        assertThat(java.util.regex.Pattern.compile("<thead>").matcher(renderedProjects).results().count()).isEqualTo(1);
        mvc.perform(get("/projects").param("view", "contracts")).andExpect(status().isOk());
        var history = mvc.perform(get("/catalog-items/" + product.getId())).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertThat(history).contains("price-history-latest", "CST-LATEST", "CST-OLD", "/invoices/" + next.getId());
        assertThat(invoices.find(shared.getId()).getPaymentSubmittedDate()).isNull();
        assertThat(invoices.find(next.getId()).getPaymentSubmittedDate()).isNull();
        tx.executeWithoutResult(status -> {
            AppUser outsider = new AppUser();
            outsider.setUsername("cost-outsider");
            outsider.setFullName("Cost visibility test");
            outsider.setPasswordHash("unused");
            outsider.setRoles(Set.of(UserRole.USER));
            em.persist(outsider);
        });
        mvc.perform(get("/invoices/cost").param("invoiceIds", selection).with(user("cost-outsider").roles("USER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/invoices/cost.xlsx").param("invoiceIds", selection).with(user("cost-outsider").roles("USER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void liveConfigurationCostUsesOnlyCheckedPartsAndDistinguishesWholeUnitEstimate() throws Exception {
        Project project = project("COST-SELECTION");
        Organization supplier = new Organization();
        supplier.setName("Supplier stage541");
        supplier.getRoles().add(OrganizationRole.SUPPLIER);
        Procurement order = order(project, organizations.save(supplier));
        var first = line(project, sample("SEL-1"), order);
        var second = line(project, sample("SEL-2"), order);
        var invoice = invoice(order, "SEL-INV", LocalDate.of(2026, 12, 1));
        bill(order, first, invoice, "1", "110");
        bill(order, second, invoice, "2", "20");
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .alwaysDo(result -> org.springframework.security.core.context.SecurityContextHolder.setContext(
                        org.springframework.security.test.context.TestSecurityContextHolder.getContext()))
                .build();
        var path = "/projects/" + project.getId() + "/configuration";
        var lineId = order.getContractLineId().toString();
        var firstKey = lineId + ":" + first.getProjectItem().getId();
        var secondKey = lineId + ":" + second.getProjectItem().getId();
        var regular = mvc.perform(get(path).param("contractLineIds", lineId)).andExpect(status().isOk()).andReturn();
        assertThat(regular.getResponse().getContentAsString()).doesNotContain("По строкам счетов", "data-cost-summary-result");
        assertThat(regular.getModelAndView().getModel()).doesNotContainKeys("cost", "costCalculation");
        mvc.perform(post(path + "/cost-summary").param("contractLineIds", lineId).param("costItems", firstKey))
                .andExpect(status().isForbidden());
        Long contractId = tx.execute(status -> TestContract.active(em, project).getContract().getId());
        var shortSummary = mvc.perform(post("/contracts/" + contractId + "/configuration/cost-summary").with(csrf())
                .param("contractLineIds", lineId).param("costItems", firstKey)).andExpect(status().isOk()).andReturn();
        assertThat(shortSummary.getResponse().getContentAsString()).contains("По счетам:", "110", "неполный итог").doesNotContain("<html");
        var combined = mvc.perform(post(path + "/cost-summary").with(csrf()).param("contractLineIds", lineId)
                .param("costItems", firstKey + "," + secondKey)).andExpect(status().isOk()).andReturn();
        var sum = (ProjectCostCalculation) combined.getModelAndView().getModel().get("costCalculation");
        assertThat(sum.actual().rubles()).isEqualByComparingTo("150");
        var filtered = mvc.perform(post(path + "/cost-summary").with(csrf()).param("contractLineIds", lineId)
                .param("costItems", firstKey).param("search", "no-matching-position")).andExpect(status().isOk()).andReturn();
        assertThat(filtered.getModelAndView().getModel()).doesNotContainKey("costCalculation");
        var unit = mvc.perform(post(path + "/cost").with(csrf()).param("all", "true"))
                .andExpect(status().isOk()).andReturn();
        assertThat(unit.getResponse().getContentAsString()).contains("Вся комплектация");
        assertThat(unit.getModelAndView().getModel().get("selectedCostItemIds")).isEqualTo(java.util.List.of());
        var subset = mvc.perform(post(path + "/cost").with(csrf()).param("all", "true")
                .param("itemIds", second.getProjectItem().getId().toString())).andExpect(status().isOk()).andReturn();
        assertThat(subset.getResponse().getContentAsString()).contains("Выбранные изделия");
        assertThat(subset.getModelAndView().getModel().get("selectedCostItemIds"))
                .isEqualTo(java.util.List.of(second.getProjectItem().getId()));
    }

    private CatalogItem sample(String designation) {
        var item = new CatalogItem();
        item.setName(designation);
        item.setDesignation(designation);
        item.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        return catalog.save(item);
    }

    private Project project(String code) {
        Project p = new Project();
        p.setDesignation(code);
        p.setName(code);
        return projects.save(p);
    }

    private Procurement order(Project p, Organization supplier) {
        Long scope = tx.execute(status -> TestContract.active(em, p).getId());
        Procurement order = new Procurement();
        order.setSupplier(supplier);
        order.setContractLineId(scope);
        return orders.create(p.getId(), order);
    }

    private ProcurementLine line(Project p, CatalogItem product, Procurement order) {
        ProjectItem item = new ProjectItem();
        item.setCatalogItem(product);
        item.setProject(p);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(item);
        allocation.setQuantity(new BigDecimal("5"));
        item.getAllocations().add(allocation);
        item = items.saveAndFlush(item);
        ProcurementLine line = new ProcurementLine();
        line.setProjectItem(item);
        line.setRequestedQuantity(new BigDecimal("5"));
        return orders.addLine(p.getId(), order.getId(), line, true);
    }

    private SupplierInvoice invoice(Procurement order, String number, LocalDate date) {
        SupplierInvoice invoice = new SupplierInvoice();
        invoice.setInvoiceNumber(number);
        invoice.setInvoiceDate(date);
        return invoices.create(order.getProject().getId(), order.getId(), invoice, null);
    }

    private void bill(Procurement order, ProcurementLine line, SupplierInvoice invoice, String quantity, String price) {
        SupplierInvoiceLine value = new SupplierInvoiceLine();
        value.setProcurementLine(line);
        value.setQuantity(new BigDecimal(quantity));
        value.setUnitPrice(new BigDecimal(price));
        invoices.addLine(order.getProject().getId(), order.getId(), invoice.getId(), value);
    }
}
