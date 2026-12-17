package ru.yurch.engflow.controller;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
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
import ru.yurch.engflow.repository.CatalogItemRepository;
import ru.yurch.engflow.repository.MeasurementUnitRepository;
import ru.yurch.engflow.repository.OrganizationRepository;
import ru.yurch.engflow.repository.ProjectItemRepository;
import ru.yurch.engflow.repository.ProjectRepository;
import ru.yurch.engflow.service.ProcurementService;
import ru.yurch.engflow.service.SupplierInvoiceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

@org.springframework.security.test.context.support.WithMockUser(username = "test-admin", roles = "ADMIN")
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_ux;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class ProjectTableUxMvcTest {

    @Autowired
    WebApplicationContext context;
    @Autowired
    ProjectRepository projects;
    @Autowired
    CatalogItemRepository catalog;
    @Autowired
    ProjectItemRepository items;
    @Autowired
    OrganizationRepository organizations;
    @Autowired
    MeasurementUnitRepository units;
    @Autowired
    ProcurementService procurements;
    @Autowired
    SupplierInvoiceService invoices;

    @Test
    void renderedPagesAndBulkEndpointsUseActualProjectData() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .alwaysDo(result -> org.springframework.security.core.context.SecurityContextHolder.setContext(
                        org.springframework.security.test.context.TestSecurityContextHolder.getContext()))
                .build();
        Project project = new Project();
        project.setName("Проверка UX");
        project.setDesignation("UX-HTTP");
        project = projects.save(project);
        ProjectItem item = item(project, "Выбранная позиция");
        ProjectItem keep = item(project, "Оставить");
        Organization supplier = new Organization();
        supplier.setName("Поставщик UX");
        supplier.getRoles().add(OrganizationRole.SUPPLIER);
        supplier = organizations.save(supplier);
        Procurement procurement = new Procurement();
        procurement.setSupplier(supplier);
        procurement = procurements.create(project.getId(), procurement);
        ProcurementLine line = new ProcurementLine();
        line.setProjectItem(item);
        line.setRequestedQuantity(BigDecimal.ONE);
        line = procurements.addLine(project.getId(), procurement.getId(), line);
        String base = "/projects/" + project.getId();
        String desk = mvc.perform(get("/").param("category", "DEMAND")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(desk).contains("UX-HTTP", base + "/configuration", "category=PAYMENT#attention",
                base + "/items/" + keep.getId() + "/edit");
        String configuration = mvc.perform(get(base + "/configuration")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(configuration).contains("configuration-parent procurement-planned", "data-select-all", "configuration-delete");
        for (String page : List.of("configuration", "procurements", "transfer-acts")) {
            String html = mvc.perform(get(base + "/" + page)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(html).contains(base + "/configuration", base + "/procurements", base + "/transfer-acts", "aria-current=\"page\"");
        }
        String planned = mvc.perform(get(base + "/procurements").param("sort", "supplier").param("direction", "asc"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(planned).contains("data-row-clickable procurement-planned");
        procurements.markRfqSent(project.getId(), procurement.getId());
        String requested = mvc.perform(get(base + "/procurements")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(requested).contains("data-row-clickable procurement-requested");
        SupplierInvoice invoice = new SupplierInvoice();
        invoice.setInvoiceNumber("UX-INVOICE");
        invoice.setInvoiceDate(LocalDate.now());
        invoice = invoices.create(project.getId(), procurement.getId(), invoice, null);
        SupplierInvoiceLine invoiceLine = new SupplierInvoiceLine();
        invoiceLine.setProcurementLine(line);
        invoiceLine.setQuantity(BigDecimal.ONE);
        invoices.addLine(project.getId(), procurement.getId(), invoice.getId(), invoiceLine);
        invoices.submitForPayment(project.getId(), procurement.getId(), invoice.getId());
        String ordered = mvc.perform(get(base + "/procurements")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(ordered).contains("data-row-clickable procurement-order");
        mvc.perform(post(base + "/procurements/delete-selected")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .param("procurementIds", procurement.getId().toString()))
                .andExpect(redirectedUrl(base + "/procurements"));
        assertThat(procurements.lines(procurement.getId())).isEmpty();
        assertThat(procurements.invoices(procurement.getId())).isEmpty();
        mvc.perform(post(base + "/items/delete-selected")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .param("itemIds", item.getId().toString()))
                .andExpect(redirectedUrl(base + "/configuration"));
        assertThat(items.existsById(item.getId())).isFalse();
        assertThat(items.existsById(keep.getId())).isTrue();
        assertThat(catalog.existsById(item.getCatalogItem().getId())).isTrue();
    }

    @Test
    void catalogFormRetainsCollectionsAfterValidationAndReturnsNewItemToProject() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .alwaysDo(result -> org.springframework.security.core.context.SecurityContextHolder.setContext(
                        org.springframework.security.test.context.TestSecurityContextHolder.getContext()))
                .build();
        Project project = new Project();
        project.setName("Form project");
        project.setDesignation("CATALOG-FORM");
        project = projects.save(project);
        ProjectItem analog = item(project, "Analog");
        Organization supplier = new Organization();
        supplier.setName("Form supplier");
        supplier.getRoles().add(OrganizationRole.SUPPLIER);
        supplier = organizations.save(supplier);
        String create = mvc.perform(get("/catalog-items/new").param("projectId", project.getId().toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(create).contains("supplier-template", "analog-search", "maker-modal");
        var invalid = mvc
                .perform(post("/catalog-items")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                        .param("projectId", project.getId().toString())
                        .param("name", "").param("suppliers[0].supplier.id", supplier.getId().toString())
                        .param("suppliers[0].supplierArticle", "UNSAVED")
                        .param("analogIds", analog.getCatalogItem().getId().toString())
                        .param("newManufacturerName", "Local manufacturer"))
                .andExpect(status().isOk()).andReturn();
        var form = (ru.yurch.engflow.dto.CatalogItemForm) invalid.getModelAndView().getModel().get("catalogItem");
        assertThat(form.getSuppliers()).singleElement().satisfies(r -> assertThat(r.getSupplierArticle()).isEqualTo("UNSAVED"));
        assertThat(form.getAnalogIds()).containsExactly(analog.getCatalogItem().getId());
        String unit = units.findByName("шт.").orElseThrow().getId().toString();
        var saved = mvc
                .perform(post("/catalog-items")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                        .param("projectId", project.getId().toString())
                        .param("name", "Catalog from project").param("measurementUnit.id", unit)
                        .param("suppliers[0].supplier.id", supplier.getId().toString())
                        .param("analogIds", analog.getCatalogItem().getId().toString())
                        .param("newManufacturerName", "Local manufacturer"))
                .andExpect(status().is3xxRedirection()).andReturn();
        assertThat(saved.getResponse().getRedirectedUrl()).startsWith("/projects/" + project.getId() + "/items/new?catalogItemId=");
    }

    @Test
    void configurationSupportsManufacturerWithSeveralRolesWithoutDuplicatingAllocations() throws Exception {
        Project project = new Project();
        project.setName("Multiple manufacturer roles");
        project.setDesignation("MULTI-ROLE-MAKER");
        project = projects.save(project);
        Organization maker = new Organization();
        maker.setName("Multirole");
        maker.getRoles().addAll(java.util.Set.of(OrganizationRole.MANUFACTURER, OrganizationRole.SUPPLIER, OrganizationRole.CUSTOMER));
        maker = organizations.save(maker);
        ProjectItem row = item(project, "Role regression");
        row.getCatalogItem().setManufacturerOrganization(maker);
        catalog.save(row.getCatalogItem());
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .alwaysDo(result -> org.springframework.security.core.context.SecurityContextHolder.setContext(
                        org.springframework.security.test.context.TestSecurityContextHolder.getContext()))
                .build();
        mvc.perform(get("/projects/" + project.getId() + "/configuration")).andExpect(status().isOk());
    }

    @Test
    void directoryBulkPreviewRendersDependenciesAndMergePropertyChoices() throws Exception {
        CatalogItem first = new CatalogItem();
        first.setName("Lifecycle first");
        first.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        first = catalog.save(first);
        CatalogItem second = new CatalogItem();
        second.setName("Lifecycle second");
        second.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        second = catalog.save(second);
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity())
                .alwaysDo(result -> org.springframework.security.core.context.SecurityContextHolder.setContext(
                        org.springframework.security.test.context.TestSecurityContextHolder.getContext()))
                .build();
        String list = mvc.perform(get("/catalog-items").param("archive", "all"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(list).contains("directory-select", "Восстановить", "Объединить");
        String deletion = mvc.perform(post("/directories/ITEMS/preview")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .param("ids", first.getId().toString(), second.getId().toString())
                .param("action", "delete")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(deletion).contains("Lifecycle first", "Lifecycle second", "Удалить только доступные записи");
        String merge = mvc
                .perform(post("/directories/ITEMS/preview")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                        .param("ids", first.getId().toString(), second.getId().toString())
                        .param("action", "merge").param("primary", first.getId().toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(merge).contains("Подтвердить объединение", "manufacturer_id");
        mvc.perform(post("/directories/ITEMS/execute")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .param("ids", first.getId().toString())
                .param("action", "archive")).andExpect(status().is3xxRedirection());
        String archived = mvc.perform(get("/catalog-items").param("archive", "archived"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(archived).contains("Lifecycle first", "В архиве").doesNotContain("Lifecycle second");
        mvc.perform(get("/catalog-items/" + first.getId() + "/edit")).andExpect(status().isOk());
    }

    private ProjectItem item(Project project, String name) {
        CatalogItem product = new CatalogItem();
        product.setName(name);
        product.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        product = catalog.save(product);
        ProjectItem item = new ProjectItem();
        item.setProject(project);
        item.setCatalogItem(product);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(item);
        allocation.setQuantity(new BigDecimal("5"));
        item.getAllocations().add(allocation);
        return items.save(item);
    }
}
