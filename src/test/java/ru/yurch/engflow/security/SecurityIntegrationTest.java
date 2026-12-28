package ru.yurch.engflow.security;

import jakarta.persistence.EntityManager;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.ProjectAssembly;
import ru.yurch.engflow.model.ProjectSubsection;
import ru.yurch.engflow.service.ContractService;
import ru.yurch.engflow.service.ContractDemandService;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.service.AccountingService;
import ru.yurch.engflow.service.CalculatedConfigurationService.QuickFilter;
import ru.yurch.engflow.service.CalculatedConfigurationService.View;
import ru.yurch.engflow.model.AppUser;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.SupplierDelivery;
import ru.yurch.engflow.model.SupplierDeliveryLine;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.repository.AppUserRepository;
import ru.yurch.engflow.repository.MeasurementUnitRepository;
import ru.yurch.engflow.service.CatalogItemService;
import ru.yurch.engflow.service.Dashboard;
import ru.yurch.engflow.service.ProcurementService;
import ru.yurch.engflow.service.ProjectService;
import ru.yurch.engflow.service.SupplierDeliveryService;
import ru.yurch.engflow.service.SupplierInvoiceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(
        properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_security;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
class SecurityIntegrationTest {

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager contractManager;

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("engflow.storage.root", storage::toString);
    }

    @Autowired
    WebApplicationContext context;
    @Autowired
    AppUserRepository users;
    @Autowired
    PasswordEncoder passwords;
    @Autowired
    UserAdministrationService administration;
    @Autowired
    ProjectService projects;
    @Autowired
    CatalogItemService catalog;
    @Autowired
    ProcurementService procurements;
    @Autowired
    SupplierInvoiceService invoices;
    @Autowired
    SupplierDeliveryService deliveries;
    @Autowired
    MeasurementUnitRepository units;
    @Autowired
    EntityManager entities;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired
    org.springframework.transaction.PlatformTransactionManager transactionManager;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        admin();
    }

    @Test
    void signInPageAndBrandAssetsArePublicBeforeAuthentication() throws Exception {
        String login = mvc.perform(get("/login").with(anonymous())).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(login).contains("/favicon.svg", "/favicon.ico", "autocomplete=\"username\"", "autocomplete=\"current-password\"",
                "name=\"_csrf\"", "aria-controls=\"password\"");
        for (String asset : List.of("/favicon.svg", "/favicon.ico", "/js/login.js")) {
            assertThat(
                    mvc.perform(get(asset).with(anonymous())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                    .isNotEmpty();
        }
        mvc.perform(get("/account/profile").with(anonymous())).andExpect(status().is3xxRedirection());
    }

    @Test
    void personalPreferencesAreScopedToTheActorAndValidated() throws Exception {
        String path = "/account/interface";
        for (var role : UserRole.values()) {
            var owner = AppPrincipal.from(account("theme-" + role.name().toLowerCase(java.util.Locale.ROOT), role));
            String defaults = mvc.perform(get(path).with(user(owner))).andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertThat(defaults).contains("--accent:#3269A6", "Настройки интерфейса", "MIDNIGHT");
            mvc.perform(post(path).with(user(owner))).andExpect(status().isForbidden());
            mvc.perform(post(path).with(user(owner)).with(csrf()).param("scheme", "NORDIC").param("accent", "#193248")
                    .param("pageSize", "100").param("darkHeader", "true").param("compact", "true").param("style", "SOFT")
                    .param("userId", "1"))
                    .andExpect(redirectedUrl(path));
            for (String invalid : List.of("#ffffff", "red;display:none", "#123456")) {
                mvc.perform(post(path).with(user(owner)).with(csrf()).param("scheme", "GRAPHITE").param("accent", invalid)
                        .param("pageSize", invalid.equals("#123456") ? "201" : "25").param("darkHeader", "false").param("compact", "false"))
                        .andExpect(redirectedUrl(path));
            }
            String saved = mvc.perform(get("/projects").with(user(owner))).andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString();
            assertThat(saved).contains("--accent:#193248", "--top:#202D3D", "--row-height:30px", "--app-bg:#F0F5F5",
                    "data-interface-style=\"SOFT\"");
            assertThat(context.getBean(CurrentUserService.class).byUsername(owner.getUsername()).settings().pageSize()).isEqualTo(100);
            mvc.perform(post(path).with(user(owner)).with(csrf()).param("scheme", "STEEL_BLUE")
                    .param("pageSize", "25").param("darkHeader", "false").param("compact", "false")).andExpect(redirectedUrl(path));
            assertThat(context.getBean(CurrentUserService.class).byUsername(owner.getUsername()).settings())
                    .isEqualTo(InterfaceSettings.DEFAULTS);
        }
        assertThat(context.getBean(CurrentUserService.class).byUsername("test-admin").settings()).isEqualTo(InterfaceSettings.DEFAULTS);
    }

    @Test
    void loginLogoutCsrfAndPasswordHashesUseRealSecurityChain() throws Exception {
        mvc.perform(get("/projects")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous()))
                .andExpect(status().is3xxRedirection());
        assertThat(mvc.perform(get("/login")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .contains("_csrf", "password");
        AppUser admin = users.findByUsername("test-admin").orElseThrow();
        assertThat(admin.getPasswordHash()).isNotEqualTo("test-admin-password");
        assertThat(passwords.matches("test-admin-password", admin.getPasswordHash())).isTrue();
        MockHttpSession original = new MockHttpSession();
        String oldId = original.getId();
        MockHttpSession authenticated = login("test-admin", "test-admin-password", original);
        assertThat(authenticated.getId()).isNotEqualTo(oldId);
        mvc.perform(get("/projects").session(authenticated)).andExpect(status().isOk());
        mvc.perform(post("/organizations").session(authenticated).param("name", "CSRF attempt")).andExpect(status().isForbidden());
        mvc.perform(post("/logout").session(authenticated).with(csrf())).andExpect(redirectedUrl("/login?logout"));
        mvc.perform(post("/login").with(csrf()).param("username", "test-admin").param("password", "incorrect"))
                .andExpect(redirectedUrl("/login?error"));
    }

    @Test
    void bootstrapIsIdempotentAndLastAdministratorCannotBeDisabledOrDemoted() {
        AppUser original = users.findByUsername("test-admin").orElseThrow();
        String hash = original.getPasswordHash();
        administration.bootstrap("unused-admin", "Another-long-password", "Other");
        assertThat(users.findByUsername("unused-admin")).isEmpty();
        assertThat(users.findByUsername("test-admin").orElseThrow().getPasswordHash()).isEqualTo(hash);
        UserForm changes = administration.form(original.getId());
        changes.setEnabled(false);
        assertThatThrownBy(() -> administration.save(original.getId(), changes)).hasMessageContaining("администратор");
        changes.setEnabled(true);
        changes.setRoles(Set.of(UserRole.USER));
        assertThatThrownBy(() -> administration.save(original.getId(), changes)).hasMessageContaining("администратор");
    }

    @Test
    void administrativeFormsRenderAndReadOnlyProjectFormsKeepServerRestrictions() throws Exception {
        AppUser administrator = users.findByUsername("test-admin").orElseThrow();
        for (String path : List.of("/admin/users", "/admin/users/new", "/admin/users/" + administrator.getId() + "/edit",
                "/account/password")) {
            mvc.perform(get(path).with(user(AppPrincipal.from(administrator)))).andExpect(status().isOk());
        }
        admin();
        AppUser observer = account("form-observer", UserRole.USER);
        Project project = project("READONLY-FORM");
        mvc.perform(get("/projects/" + project.getId() + "/edit").with(user(AppPrincipal.from(observer))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/users/new").with(user(AppPrincipal.from(observer)))).andExpect(status().isForbidden());
        admin();
        Fixture fixture = fixture();
        context.getBean(ru.yurch.engflow.service.CatalogItemAnalogService.class)
                .add(fixture.firstLine.getProjectItem().getCatalogItem().getId(), item("Form analogue").getId());
        String path = "/projects/" + fixture.first.getId() + "/items/" + fixture.firstLine.getProjectItem().getId()
                + "/analog-replacement";
        String replacement = mvc.perform(get(path).with(user(AppPrincipal.from(fixture.lead))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(replacement).contains("action=\"" + path + "\"", "name=\"_csrf\"");
    }

    @Test
    void engineersAreAssignedManyToManyAndCannotAlterTheirOwnAssignments() throws Exception {
        AppUser first = account("engineer-a", UserRole.LEAD_ENGINEER, UserRole.ACCOUNTANT);
        AppUser second = account("engineer-b", UserRole.LEAD_ENGINEER);
        Project own = project("OWN", first, second);
        Project other = project("OTHER", second);
        assertThat(own.getResponsibleEngineers()).hasSize(2);
        mvc.perform(projectPost(other, "Unauthorised").with(user(AppPrincipal.from(first)))).andExpect(status().isForbidden());
        mvc.perform(projectPost(own, "Allowed").with(user(AppPrincipal.from(first)))).andExpect(status().is3xxRedirection());
        mvc.perform(projectPost(own, "Assignment forgery").param("responsibleEngineerIds", first.getId().toString())
                .with(user(AppPrincipal.from(first)))).andExpect(status().isForbidden());
        mvc.perform(post("/projects").with(csrf()).with(user(AppPrincipal.from(first)))
                .param("designation", "AUTO-ASSIGNED").param("name", "Automatic"))
                .andExpect(status().is3xxRedirection());
        admin();
        Project created = projects.findAll().stream().filter(p -> p.getDesignation().equals("AUTO-ASSIGNED")).findFirst().orElseThrow();
        assertThat(created.getResponsibleEngineers()).extracting(AppUser::getId).containsExactly(first.getId());
        mvc.perform(post("/projects").with(csrf()).with(user(AppPrincipal.from(first)))
                .param("designation", "FORGED").param("name", "Forged").param("responsibleEngineerIds", second.getId().toString()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/projects/" + other.getId() + "/edit").with(user(AppPrincipal.from(first))))
                .andExpect(status().isForbidden());
    }

    @Test
    void leadCanCreateReferencesWithLinksButCannotEditExistingRecordsOrManufacturersRoles() throws Exception {
        AppUser lead = account("reference-engineer", UserRole.LEAD_ENGINEER);
        Organization supplier = supplier();
        CatalogItem analog = item("Original");
        String unit = units.findByName("шт.").orElseThrow().getId().toString();
        mvc.perform(post("/catalog-items").with(csrf()).with(user(AppPrincipal.from(lead))).param("name", "Created with links")
                .param("measurementUnit.id", unit).param("analogIds", analog.getId().toString())
                .param("suppliers[0].supplier.id", supplier.getId().toString())).andExpect(status().is3xxRedirection());
        admin();
        CatalogItem created = catalog.findAll("Created with links").getFirst();
        assertThat(
                jdbc.queryForObject("select count(*) from catalog_item_analogs where first_catalog_item_id=? or second_catalog_item_id=?",
                        Long.class, created.getId(), created.getId()))
                .isEqualTo(1);
        mvc.perform(post("/catalog-items/" + created.getId()).with(csrf()).with(user(AppPrincipal.from(lead)))
                .param("name", "Changed").param("measurementUnit.id", unit)).andExpect(status().isForbidden());
        mvc.perform(post("/catalog-items").with(csrf()).with(user(AppPrincipal.from(lead))).param("name", "Role forgery")
                .param("measurementUnit.id", unit).param("manufacturerId", supplier.getId().toString())).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from organization_roles where organization_id=? and role='MANUFACTURER'",
                Long.class, supplier.getId())).isZero();
        mvc.perform(post("/catalog-items/" + created.getId() + "/analogs").with(csrf()).with(user(AppPrincipal.from(lead)))
                .param("analogId", analog.getId().toString())).andExpect(status().isForbidden());
        mvc.perform(post("/catalog-items/" + created.getId() + "/suppliers").with(csrf()).with(user(AppPrincipal.from(lead)))
                .param("supplier.id", supplier.getId().toString())).andExpect(status().isForbidden());
        mvc.perform(post("/organizations").with(csrf()).with(user(AppPrincipal.from(lead))).param("name", "New organization")
                .param("roles", "SUPPLIER")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/organizations/" + supplier.getId()).with(csrf()).with(user(AppPrincipal.from(lead)))
                .param("name", "Changed organization").param("roles", "MANUFACTURER")).andExpect(status().isForbidden());
        mvc.perform(post("/organizations/" + supplier.getId() + "/contacts").with(csrf()).with(user(AppPrincipal.from(lead)))
                .param("fullName", "Contact")).andExpect(status().isForbidden());
        mvc.perform(post("/directories/items/execute").with(csrf()).with(user(AppPrincipal.from(lead)))
                .param("ids", created.getId().toString()).param("action", "archive")).andExpect(status().isForbidden());
        mvc.perform(get("/admin/users").with(user(AppPrincipal.from(lead)))).andExpect(status().isForbidden());
    }

    @Test
    void accountantReadsDocumentsAndFilesButCannotChangeProjectOrRegisterReceipt() throws Exception {
        Fixture fixture = fixture();
        AppUser accountant = account("accountant", UserRole.ACCOUNTANT);
        mvc.perform(get("/invoices/" + fixture.invoice.getId()).with(user(AppPrincipal.from(accountant)))).andExpect(status().isOk());
        mvc.perform(get("/invoices/" + fixture.invoice.getId() + "/file").with(user(AppPrincipal.from(accountant))))
                .andExpect(status().isOk());
        String path = "/projects/" + fixture.first.getId() + "/procurements/" + fixture.firstOrder.getId();
        String procurement = mvc.perform(get(path).with(user(AppPrincipal.from(accountant)))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(procurement).contains("Позиции закупки", "Security part", ">2<")
                .doesNotContain("Добавить позицию", "Добавить приход", "Присоединить позиции", "Удалить закупку", path + "/edit");
        mvc.perform(get(path + "/edit").with(user(AppPrincipal.from(accountant)))).andExpect(status().isForbidden());
        String foreign = "/projects/" + fixture.second.getId();
        String configuration = mvc.perform(get(foreign + "/configuration").with(user(AppPrincipal.from(fixture.lead))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(configuration).contains("Security part", "Рассчитать стоимость")
                .doesNotContain("Добавить позицию", "Удалить выбранные", ">Изм.<", foreign + "/items/");
        var item = fixture.firstLine.getProjectItem().getCatalogItem();
        mvc.perform(get("/catalog-items/" + item.getId()).with(user(AppPrincipal.from(fixture.lead))))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.view().name("catalog-items/details"));
        mvc.perform(get("/catalog-items/" + item.getId() + "/edit").with(user(AppPrincipal.from(fixture.lead))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/organizations/" + fixture.firstOrder.getSupplier().getId()).with(user(AppPrincipal.from(accountant))))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.view().name("organizations/details"));
        mvc.perform(projectPost(fixture.first, "Denied").with(user(AppPrincipal.from(accountant)))).andExpect(status().isForbidden());
        mvc.perform(receiptPost(fixture.firstBilled, "1").with(user(AppPrincipal.from(accountant))))
                .andExpect(status().isOk());
        mvc.perform(post("/projects/" + fixture.first.getId() + "/procurements/" + fixture.firstOrder.getId() + "/rfq-sent")
                .with(csrf()).with(user(AppPrincipal.from(accountant)))).andExpect(status().isForbidden());
    }

    @Test
    void receiptAuthorIsServerControlledAndOriginalAuthorSurvivesEdits() throws Exception {
        Fixture fixture = fixture();
        invoices.confirmPayment(fixture.invoice.getId(), LocalDate.now());
        AppUser registrar = account("registrar", UserRole.USER);
        mvc.perform(receiptPost(fixture.firstBilled, "1")
                .param("createdById", users.findByUsername("test-admin").orElseThrow().getId().toString())
                .param("createdByName", "Forged").with(user(AppPrincipal.from(registrar)))).andExpect(status().is3xxRedirection());
        admin();
        SupplierDelivery receipt = deliveries.findByProcurement(fixture.first.getId(), fixture.firstOrder.getId()).getFirst();
        assertThat(receipt.getCreatedById()).isEqualTo(registrar.getId());
        assertThat(receipt.getCreatedByName()).isEqualTo(registrar.getFullName());
        assertThat(receipt.getCreatedAt()).isNotNull();
        String path = deliveryPath(fixture.first, fixture.firstOrder) + "/" + receipt.getId();
        mvc.perform(post(path).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("receivedDate", LocalDate.now().toString())).andExpect(status().isForbidden());
        mvc.perform(post(path + "/delete").with(csrf()).with(user(AppPrincipal.from(fixture.lead)))).andExpect(status().isForbidden());
        mvc.perform(post(path).with(csrf()).with(user(AppPrincipal.from(registrar))).param("revision", "0")
                .param("receivedDate", LocalDate.now().toString())
                .param("lines[0].supplierInvoiceLine.id", fixture.firstBilled.getId().toString())
                .param("lines[0].quantity", "1").param("createdByName", "Forged on edit")).andExpect(status().is3xxRedirection());
        admin();
        SupplierDelivery updated = deliveries.find(fixture.first.getId(), fixture.firstOrder.getId(), receipt.getId());
        assertThat(updated.getCreatedById()).isEqualTo(registrar.getId());
        assertThat(updated.getCreatedByName()).isEqualTo(registrar.getFullName());
        assertThat(updated.getEditedById()).isEqualTo(registrar.getId());
        assertThat(updated.getEditedAt()).isNotNull();
        mvc.perform(receiptPost(fixture.secondBilled, "1")
                .with(user(AppPrincipal.from(fixture.lead)))).andExpect(status().is3xxRedirection());
        admin();
        SupplierDelivery foreign = deliveries.findByProcurement(fixture.second.getId(), fixture.secondOrder.getId()).getFirst();
        mvc.perform(post(deliveryPath(fixture.second, fixture.secondOrder) + "/" + foreign.getId() + "/delete")
                .with(csrf()).with(user(AppPrincipal.from(registrar)))).andExpect(status().isForbidden());
    }

    @Test
    void sharedInvoiceAllowsOwnedLinesButRequiresEveryProjectForCommonChanges() throws Exception {
        Fixture fixture = fixture();
        String own = "/projects/" + fixture.first.getId() + "/procurements/" + fixture.firstOrder.getId() + "/invoices/"
                + fixture.invoice.getId();
        mvc.perform(post(own + "/lines/" + fixture.firstBilled.getId()).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("quantity", "2").param("unitPrice", "42")).andExpect(status().is3xxRedirection());
        mvc.perform(post(own + "/lines/" + fixture.secondBilled.getId()).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("quantity", "1").param("unitPrice", "100")).andExpect(status().isForbidden());
        mvc.perform(post("/invoices/" + fixture.invoice.getId()).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("invoiceNumber", "Forged").param("invoiceDate", LocalDate.now().toString()).param("currencyCode", "RUB"))
                .andExpect(status().isForbidden());
        mvc.perform(post(own + "/submit-payment").with(csrf()).with(user(AppPrincipal.from(fixture.lead))))
                .andExpect(status().isForbidden());
        mvc.perform(post(own + "/file/delete").with(csrf()).with(user(AppPrincipal.from(fixture.lead)))).andExpect(status().isForbidden());
        admin();
        assertThat(invoices.lines(fixture.invoice.getId()).stream().filter(l -> l.getId().equals(fixture.firstBilled.getId()))
                .findFirst().orElseThrow().getUnitPrice()).isEqualByComparingTo("42");
        assertThat(invoices.lines(fixture.invoice.getId()).stream().filter(l -> l.getId().equals(fixture.secondBilled.getId()))
                .findFirst().orElseThrow().getQuantity()).isEqualByComparingTo("2");
        assertThat(invoices.find(fixture.invoice.getId()).getPaymentSubmittedById())
                .isEqualTo(users.findByUsername("test-admin").orElseThrow().getId());
    }

    @Test
    void dashboardAndProjectScopeDefaultToAssignedProjectsAndDeduplicateSharedInvoices() throws Exception {
        Fixture fixture = fixture();
        fixture.invoice.setPaymentSubmittedDate(null);
        entities.flush();
        var own = mvc.perform(get("/").with(user(AppPrincipal.from(fixture.lead)))).andExpect(status().isOk()).andReturn();
        assertThat(own.getModelAndView().getModel().get("mine")).isEqualTo(true);
        Dashboard desk = (Dashboard) own.getModelAndView().getModel().get("desk");
        assertThat(desk.projects()).extracting(Dashboard.ProjectRow::id).containsExactly(fixture.first.getId());
        var all = mvc.perform(get("/").param("mine", "false").with(user(AppPrincipal.from(fixture.lead)))).andExpect(status().isOk())
                .andReturn();
        assertThat(((Dashboard) all.getModelAndView().getModel().get("desk")).projects()).extracting(Dashboard.ProjectRow::id)
                .contains(fixture.first.getId(), fixture.second.getId());
        assertThat(desk.counts().get(Dashboard.Category.PAYMENT)).isEqualTo(1);
        var list = mvc.perform(get("/projects").with(user(AppPrincipal.from(fixture.lead)))).andExpect(status().isOk()).andReturn();
        assertThat((List<?>) list.getModelAndView().getModel().get("projects")).hasSize(1);
    }

    @Test
    void changingRolesOrDisablingUserInvalidatesExistingSessionAndAssignmentsStopGrantingRights() throws Exception {
        AppUser lead = account("session-engineer", UserRole.LEAD_ENGINEER);
        Project project = project("SESSION-PROJECT", lead);
        MockHttpSession session = login(lead.getUsername(), "Long-test-password!", new MockHttpSession());
        admin();
        UserForm changes = administration.form(lead.getId());
        changes.setRoles(Set.of(UserRole.USER));
        administration.save(lead.getId(), changes);
        org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
        mvc.perform(get("/projects").session(session)).andExpect(redirectedUrl("/login?expired"));
        mvc.perform(projectPost(project, "Still assigned").with(user(AppPrincipal.from(users.findById(lead.getId()).orElseThrow()))))
                .andExpect(status().isForbidden());
        MockHttpSession next = login(lead.getUsername(), "Long-test-password!", new MockHttpSession());
        admin();
        changes.setEnabled(false);
        administration.save(lead.getId(), changes);
        org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
        mvc.perform(get("/projects").session(next)).andExpect(redirectedUrl("/login?expired"));
    }

    @Test
    void ownPasswordChangeEndsSessionAndOldPasswordStopsWorking() throws Exception {
        AppUser user = account("password-user", UserRole.USER);
        MockHttpSession session = login(user.getUsername(), "Long-test-password!", new MockHttpSession());
        mvc.perform(post("/account/password").with(csrf()).session(session).param("oldPassword", "Long-test-password!")
                .param("newPassword", "Changed-long-password!").param("confirmation", "Changed-long-password!"))
                .andExpect(redirectedUrl("/login?password"));
        mvc.perform(post("/login").with(csrf()).param("username", user.getUsername()).param("password", "Long-test-password!"))
                .andExpect(redirectedUrl("/login?error"));
        login(user.getUsername(), "Changed-long-password!", new MockHttpSession());
    }

    @Test
    void administratorCreatesMultipleRolesResetsPasswordAndLoginDateIsRecorded() throws Exception {
        mvc.perform(post("/admin/users").with(csrf()).with(user(AppPrincipal.from(users.findByUsername("test-admin").orElseThrow())))
                .param("username", "managed-user").param("fullName", "Managed employee").param("email", "employee@example.test")
                .param("roles", "USER", "ACCOUNTANT").param("enabled", "true").param("password", "Initial-long-password!"))
                .andExpect(status().is3xxRedirection());
        AppUser managed = users.findByUsername("managed-user").orElseThrow();
        assertThat(managed.getRoles()).containsExactlyInAnyOrder(UserRole.USER, UserRole.ACCOUNTANT);
        assertThat(passwords.matches("Initial-long-password!", managed.getPasswordHash())).isTrue();
        MockHttpSession session = login(managed.getUsername(), "Initial-long-password!", new MockHttpSession());
        assertThat(jdbc.queryForObject("select last_login_at from app_users where id=?", java.sql.Timestamp.class, managed.getId()))
                .isNotNull();
        admin();
        UserForm changes = administration.form(managed.getId());
        changes.setPassword("Reset-long-password!");
        administration.save(managed.getId(), changes);
        org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
        mvc.perform(get("/projects").session(session)).andExpect(redirectedUrl("/login?expired"));
        login(managed.getUsername(), "Reset-long-password!", new MockHttpSession());
    }

    @Test
    void missingBootstrapCredentialsFailWithoutInventingAnAdministrator() {
        jdbc.update("update app_users set enabled=false where username='test-admin'");
        assertThatThrownBy(() -> administration.bootstrap("", "", "Bootstrap"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ENGFLOW_ADMIN_USERNAME");
    }

    @Test
    void forgedBulkSelectionDoesNotDeleteThePermittedProcurementBeforeRejectingForeignOne() throws Exception {
        Fixture fixture = fixture();
        mvc.perform(post("/projects/" + fixture.first.getId() + "/procurements/delete-selected").with(csrf())
                .with(user(AppPrincipal.from(fixture.lead)))
                .param("procurementIds", fixture.firstOrder.getId().toString(), fixture.secondOrder.getId().toString()))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from procurements where id=? and deleted_at is null", Long.class,
                fixture.firstOrder.getId())).isEqualTo(1);
    }

    @Test
    void invoiceStatusRejectsPartialProjectAccessNonWritersAndUnconfirmedRequests() throws Exception {
        var fixture = fixture();
        String url = "/invoices/" + fixture.invoice.getId() + "/payment-status";
        for (var actor : java.util.List.of(fixture.lead, account("status-user-" + fixture.invoice.getId(), UserRole.USER),
                account("status-accountant-" + fixture.invoice.getId(), UserRole.ACCOUNTANT))) {
            mvc.perform(post(url).with(csrf()).with(user(AppPrincipal.from(actor))).param("submitted", "false")
                    .param("revision", "0").param("confirmed", "true")).andExpect(status().isForbidden());
        }
        mvc.perform(post(url).param("submitted", "false").param("revision", "0").param("confirmed", "true"))
                .andExpect(status().isForbidden());
        admin();
        assertThat(invoices.find(fixture.invoice.getId()).getPaymentSubmittedDate()).isNotNull();
        assertThat(invoices.paymentControl(fixture.invoice.getId()).revision()).isZero();
    }

    @Test
    void engineerResponsibleForAllInvoiceProjectsCanChangeHeaderAndSubmitWithServerAuthorship() throws Exception {
        Fixture fixture = fixture();
        fixture.second.getResponsibleEngineerIds().add(fixture.lead.getId());
        fixture.second.getResponsibleEngineerIds().addAll(fixture.second.getResponsibleEngineers().stream()
                .map(AppUser::getId).toList());
        projects.update(fixture.second.getId(), fixture.second);
        entities.flush();
        String statusUrl = "/invoices/" + fixture.invoice.getId() + "/payment-status";
        for (String page : List.of("/invoices/" + fixture.invoice.getId(), "/projects/" + fixture.first.getId()
                + "/procurements/" + fixture.firstOrder.getId() + "/invoices/" + fixture.invoice.getId())) {
            String html = mvc.perform(get(page).with(user(AppPrincipal.from(fixture.lead)))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(html).contains("data-invoice-payment-status", "data-status-off", "не отзывается")
                    .doesNotContain("Зарегистрировать передачу вручную");
        }
        mvc.perform(post(statusUrl).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("submitted", "false").param("revision", "0").param("confirmed", "false")).andExpect(status().is3xxRedirection());
        assertThat(invoices.find(fixture.invoice.getId()).getPaymentSubmittedDate()).isNotNull();
        mvc.perform(post(statusUrl).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("submitted", "false").param("revision", "0").param("confirmed", "true")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/invoices/" + fixture.invoice.getId()).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("invoiceNumber", "PERMITTED").param("invoiceDate", LocalDate.now().toString()).param("currencyCode", "RUB")
                .param("paymentSubmittedDate", LocalDate.now().toString())).andExpect(status().is3xxRedirection());
        assertThat(invoices.find(fixture.invoice.getId()).getPaymentSubmittedDate()).isNull();
        String revision = Long.toString(invoices.paymentControl(fixture.invoice.getId()).revision());
        mvc.perform(post(statusUrl).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("submitted", "true").param("revision", revision).param("confirmed", "true")
                .param("paymentSubmittedById", "0").param("paymentSubmittedByName", "Forged")).andExpect(status().is3xxRedirection());
        admin();
        mvc.perform(post(statusUrl).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("submitted", "false").param("revision", "0").param("confirmed", "true"))
                .andExpect(status().is3xxRedirection());
        admin();
        assertThat(invoices.find(fixture.invoice.getId()).getInvoiceNumber()).isEqualTo("PERMITTED");
        assertThat(invoices.find(fixture.invoice.getId()).getPaymentSubmittedById()).isEqualTo(fixture.lead.getId());
        assertThat(invoices.lines(fixture.invoice.getId())).hasSize(2);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentReceiptsCannotExceedOrderedQuantity() throws Exception {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Fixture fixture = transaction.execute(status -> {
            admin();
            var f = fixture();
            invoices.confirmPayment(f.invoice.getId(), LocalDate.now());
            return f;
        });
        AppUser registrar = transaction.execute(status -> account("race-registrar", UserRole.USER));
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> register = () -> {
                authenticate(registrar);
                start.await();
                try {
                    deliveries.create(fixture.invoice.getId(), null, delivery(fixture.firstBilled, "2"));
                    return true;
                } catch (IllegalArgumentException exception) {
                    return false;
                } finally {
                    SecurityContextHolder.clearContext();
                }
            };
            var first = pool.submit(register);
            var second = pool.submit(register);
            start.countDown();
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(true, false);
        }
        assertThat(jdbc.queryForObject("select sum(quantity) from supplier_delivery_lines where procurement_line_id=?",
                BigDecimal.class, fixture.firstLine.getId())).isEqualByComparingTo("2");
    }

    @Test
    void receiptValidationIsAtomicAcrossProjectsAndRejectsWrongScope() {
        var f = fixture();
        Long id = f.invoice.getId();
        var input = delivery(f.firstBilled, "1");
        assertThatThrownBy(() -> deliveries.create(id, null, input)).hasMessageContaining("оплата");
        invoices.confirmPayment(id, LocalDate.now());
        assertThatThrownBy(() -> deliveries.create(id, f.secondOrder.getId(), input)).hasMessageContaining("принадлежность");
        for (var date : List.of(LocalDate.now().minusDays(1), LocalDate.now().plusDays(1))) {
            input.setReceivedDate(date);
            assertThatThrownBy(() -> deliveries.create(id, null, input)).hasMessageContaining("дату");
        }
        input.setReceivedDate(LocalDate.now());
        for (String q : List.of("-1", "0", "3")) {
            assertThatThrownBy(() -> deliveries.create(id, null, delivery(f.firstBilled, q))).isInstanceOf(IllegalArgumentException.class);
        }
        input.getLines().addAll(delivery(f.secondBilled, "3").getLines());
        assertThatThrownBy(() -> deliveries.create(id, null, input)).hasMessageContaining("Остаток");
        assertThat(deliveries.history(id)).isEmpty();
    }

    @Test
    void accountantCanCorrectOwnReceiptAndAdminCanDeleteItWithAudit() throws Exception {
        var f = fixture();
        Long id = f.invoice.getId();
        invoices.confirmPayment(id, LocalDate.now());
        var actor = account("receiver", UserRole.ACCOUNTANT);
        authenticate(actor);
        var receipt = deliveries.create(id, null, delivery(f.secondBilled, "1")).getFirst();
        entities.flush();
        Long order = f.secondOrder.getId();
        Long project = f.second.getId();
        var input = deliveries.prepareForEdit(project, order, receipt.getId());
        input.getLines().getFirst().setQuantity(BigDecimal.valueOf(2));
        deliveries.update(project, order, receipt.getId(), input);
        assertThat(deliveries.positions(id, order, null).getFirst().remaining()).isEqualByComparingTo("0");
        assertThatThrownBy(() -> deliveries.update(project, order, receipt.getId(), input)).hasMessageContaining("изменён");
        admin();
        deliveries.delete(project, order, receipt.getId(), receipt.getRevision());
        assertThat(jdbc.queryForObject("select created_by_id from receipt_deletions where delivery_id=? and quantity=2 "
                + "and deleted_by_id<>created_by_id and invoice_id=?", Long.class, receipt.getId(), id)).isEqualTo(actor.getId());
        assertThat(deliveries.positions(id, order, null).getFirst().remaining()).isEqualByComparingTo("2");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentEditRemovalRegistrationAndWorkshopConfirmationRespectBalances() throws Exception {
        var tx = new TransactionTemplate(transactionManager);
        var f = tx.execute(status -> {
            admin();
            var data = fixture();
            invoices.confirmPayment(data.invoice.getId(), LocalDate.now());
            return data;
        });
        Long invoice = f.invoice.getId();
        Long project = f.first.getId();
        Long order = f.firstOrder.getId();
        Long receipt = deliveries.create(invoice, null, delivery(f.firstBilled, "1")).getFirst().getId();
        Runnable edit = () -> {
            var input = delivery(f.firstBilled, "2");
            input.setRevision(0L);
            deliveries.update(project, order, receipt, input);
        };
        assertThat(race(edit, edit)).containsExactlyInAnyOrder(true, false);
        assertThat(deliveries.find(project, order, receipt).getRevision()).isOne();
        Runnable register = () -> deliveries.create(invoice, null, delivery(f.firstBilled, "2"));
        assertThat(race(register, () -> deliveries.delete(project, order, receipt, 1L))).endsWith(true);
        var saved = deliveries.findByProcurement(project, order);
        if (saved.isEmpty()) {
            register.run();
        }
        var current = deliveries.findByProcurement(project, order).getFirst();
        assertThat(current.getLines().getFirst().getQuantity()).isEqualByComparingTo("2");
        Long actId = tx.execute(status -> {
            var act = new ru.yurch.engflow.model.TransferAct();
            act.setNumber(999);
            act.setYear(2099);
            act.setProject(f.first);
            act.assignContract(f.firstOrder.getContractLine());
            act.setDeliveredBy("A");
            act.setReceivedBy("B");
            var row = new ru.yurch.engflow.model.TransferActItem();
            row.setTransferAct(act);
            row.setQuantity(BigDecimal.ONE);
            row.setProjectItemAllocation(
                    entities.find(ProjectItem.class, f.firstLine.getProjectItem().getId()).getAllocations().getFirst());
            act.getItems().add(row);
            entities.persist(act);
            return act.getId();
        });
        var acts = context.getBean(ru.yurch.engflow.service.TransferActService.class);
        assertThat(race(() -> acts.finalizeAct(actId), () -> deliveries.delete(project, order, current.getId(), current.getRevision())))
                .containsExactlyInAnyOrder(true, false);
        assertThat(deliveries.findByProcurement(project, order).isEmpty()).isNotEqualTo(acts.findById(actId).isTransferred());
    }

    private List<Boolean> race(Runnable left, Runnable right) throws Exception {
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = List.of(left, right).stream().map(action -> pool.submit(() -> {
                admin();
                try {
                    start.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    action.run();
                    return true;
                } catch (IllegalArgumentException | IllegalStateException rejected) {
                    return false;
                } finally {
                    org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
                }
            })).toList();
            return List.of(results.getFirst().get(), results.getLast().get());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(UserRole.class)
    void everyRoleCanReceiveEditAndDeleteOwnRowsOutsideAssignedProjects(UserRole role) throws Exception {
        var f = fixture();
        invoices.confirmPayment(f.invoice.getId(), LocalDate.now());
        var actor = account("receiver-" + role.name().toLowerCase(java.util.Locale.ROOT), role);
        var principal = AppPrincipal.from(actor);
        String url = "/invoices/" + f.invoice.getId();
        mvc.perform(get(url + "/deliveries/new").with(user(principal))).andExpect(status().isOk());
        mvc.perform(receiptPost(f.secondBilled, "1").with(user(principal))).andExpect(status().is3xxRedirection());
        admin();
        var receipt = deliveries.history(f.invoice.getId()).getFirst();
        assertThat(receipt.getCreatedById()).isEqualTo(actor.getId());
        String entry = deliveryPath(f.second, f.secondOrder) + "/" + receipt.getId();
        String history = mvc.perform(get(url).with(user(principal))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(history).contains(entry + "/edit", entry + "/delete");
        mvc.perform(post(entry).with(csrf()).with(user(principal)).param("receivedDate", LocalDate.now().toString())
                .param("revision", "0").param("lines[0].supplierInvoiceLine.id", f.secondBilled.getId().toString())
                .param("lines[0].quantity", "2")).andExpect(status().is3xxRedirection());
        mvc.perform(post(entry + "/delete").with(csrf()).with(user(principal)).param("revision", "1"))
                .andExpect(status().is3xxRedirection());
        admin();
        assertThat(deliveries.history(f.invoice.getId())).isEmpty();
    }

    @Test
    void historicalUnpaidAnonymousReceiptCanOnlyBeReducedAndRemovedByAdmin() {
        var f = fixture();
        var existing = delivery(f.firstBilled, "2");
        existing.setReceivedDate(LocalDate.now().minusMonths(1));
        existing.setProcurement(f.firstOrder);
        var line = existing.getLines().getFirst();
        line.setDelivery(existing);
        line.setProcurementLine(f.firstLine);
        entities.persist(existing);
        entities.flush();
        Long project = f.first.getId();
        Long order = f.firstOrder.getId();
        Long id = existing.getId();
        var input = deliveries.prepareForEdit(project, order, id);
        input.getLines().getFirst().setQuantity(BigDecimal.ONE);
        authenticate(f.lead);
        assertThatThrownBy(() -> deliveries.delete(project, order, id, 0L))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        admin();
        deliveries.update(project, order, id, input);
        assertThat(existing.getCreatedById()).isNull();
        assertThat(existing.getReceivedDate()).isEqualTo(LocalDate.now().minusMonths(1));
        input.setRevision(existing.getRevision());
        input.getLines().getFirst().setQuantity(BigDecimal.valueOf(2));
        assertThatThrownBy(() -> deliveries.update(project, order, id, input)).hasMessageContaining("оплата");
        deliveries.delete(project, order, id, existing.getRevision());
        assertThat(f.invoice.getPaidDate()).isNull();
    }

    @Test
    void fractionsRespectUnitStepAndOwnQuantityIsAvailableOnEdit() {
        var f = fixture();
        f.firstLine.getProjectItem().getCatalogItem().setMeasurementUnit(units.findByName("м").orElseThrow());
        invoices.confirmPayment(f.invoice.getId(), LocalDate.now());
        var first = deliveries.create(f.invoice.getId(), null, delivery(f.firstBilled, "0.8")).getFirst();
        deliveries.create(f.invoice.getId(), null, delivery(f.firstBilled, "0.5"));
        assertThat(deliveries.positions(null, null, first).getFirst().maximum()).isEqualByComparingTo("1.5");
        assertThatThrownBy(() -> deliveries.create(f.invoice.getId(), null, delivery(f.firstBilled, "0.05"))).hasMessageContaining("шагу");
    }

    @Test
    void accountantLandingAndSharedInvoicePayment() throws Exception {
        var f = fixture();
        var accountant = account("ledger", UserRole.ACCOUNTANT);
        var viewer = account("observer", UserRole.USER);
        var mixed = account("both", UserRole.LEAD_ENGINEER, UserRole.ACCOUNTANT);
        var today = LocalDate.now();
        var paid = today.minusDays(2);
        f.firstBilled.setDeliveryTermType(ru.yurch.engflow.model.DeliveryTermType.CALENDAR_DAYS);
        f.firstBilled.setDeliveryTermDays(5);
        f.firstBilled.setPlannedDeliveryDate(today.plusDays(5));
        f.secondBilled.setDeliveryTermType(ru.yurch.engflow.model.DeliveryTermType.FIXED_DATE);
        f.secondBilled.setPlannedDeliveryDate(today.minusDays(1));
        entities.flush();
        var session = login("ledger", "Long-test-password!", new MockHttpSession());
        mvc.perform(get("/").session(session)).andExpect(redirectedUrl("/accounting"));
        var result = mvc.perform(get("/accounting").session(session).param("query", f.first.getDesignation()))
                .andExpect(status().isOk()).andReturn();
        var desk = (ru.yurch.engflow.service.AccountingService.Desk) result.getModelAndView().getModel().get("desk");
        assertThat(desk.counts().get(AccountingService.Category.DUE)).isOne();
        assertThat(desk.counts().get(AccountingService.Category.OVERDUE)).isZero();
        assertThat(desk.count(AccountingService.Category.ALL)).isEqualTo(
                desk.counts().entrySet().stream().filter(entry -> entry.getKey() != AccountingService.Category.ALL)
                        .mapToInt(java.util.Map.Entry::getValue).sum());
        mvc.perform(get("/accounting").session(session).param("category", "DUE").param("query", "impossible-match"))
                .andExpect(status().isOk()).andDo(noMatch -> {
                    var filtered = (AccountingService.Desk) noMatch.getModelAndView().getModel().get("desk");
                    assertThat(filtered.total()).isZero();
                    assertThat(filtered.counts()).isEqualTo(desk.counts());
                    assertThat(noMatch.getResponse().getContentAsString()).contains("aria-current=\"true\"", "category=DUE");
                });
        assertThat(desk.rows()).singleElement().satisfies(r -> assertThat(r.projects()).contains(f.second.getDesignation()));
        assertThat(result.getResponse().getContentAsString()).contains("Бухгалтер", "Employee ledger", "payment-dialog")
                .doesNotContain("Рабочий стол инженера");
        var html = mvc.perform(get("/").with(user(AppPrincipal.from(mixed)))).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("Рабочий стол инженера", "Рабочий стол бухгалтера", "Ведущий инженер", "Бухгалтер");
        String url = "/invoices/" + f.invoice.getId() + "/confirm-payment";
        for (var forbidden : List.of(viewer, f.lead)) {
            mvc.perform(get("/accounting").with(user(AppPrincipal.from(forbidden)))).andExpect(status().isForbidden());
            mvc.perform(post(url).with(csrf()).with(user(AppPrincipal.from(forbidden))).param("paidDate", paid.toString()))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post(url).session(session).param("paidDate", paid.toString())).andExpect(status().isForbidden());
        mvc.perform(post(url).session(session).with(csrf()).param("paidDate", paid.toString())
                .param("paymentConfirmedById", "999").param("paymentConfirmedByName", "Forged")).andExpect(redirectedUrl("/accounting"));
        entities.flush();
        assertThat(f.invoice.getPaidDate()).isEqualTo(paid);
        assertThat(f.invoice.getPaymentConfirmedByName()).isEqualTo(accountant.getFullName());
        assertThat(f.invoice.getPaymentConfirmedById()).isEqualTo(accountant.getId());
        assertThat(f.invoice.getPaymentConfirmedAt()).isNotNull();
        assertThat(f.firstBilled.getPlannedDeliveryDate()).isEqualTo(paid.plusDays(5));
        assertThat(f.firstBilled.isPreliminary()).isFalse();
        assertThat(f.secondBilled.getPlannedDeliveryDate()).isEqualTo(today.minusDays(1));
        assertThat(ledger(f, "OVERDUE").total()).isOne();
        String details = mvc.perform(get("/invoices/" + f.invoice.getId()).with(user(AppPrincipal.from(f.lead))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(details).contains("Оплачен", "Employee ledger").doesNotContain("Редактировать счет");
        admin();
        deliveries.create(f.invoice.getId(), null, delivery(f.firstBilled, "2"));
        deliveries.create(f.invoice.getId(), null, delivery(f.secondBilled, "2"));
        entities.flush();
        assertThat(ledger(f, "ALL").total()).isOne();
        assertThat(ledger(f, "COMPLETED").total()).isOne();
        var service = context.getBean(AccountingService.class);
        var filtered = service.load(new AccountingService.Filter("", AccountingService.Category.COMPLETED, null, null, false, 1,
                f.firstOrder.getSupplier().getId(), f.second.getId()));
        assertThat(filtered.rows()).containsExactlyElementsOf(ledger(f, "COMPLETED").rows());
        assertThat(service.load(new AccountingService.Filter("", AccountingService.Category.ALL, null, null, false, 1,
                -1L, f.first.getId())).total()).isZero();
        assertThatThrownBy(() -> invoices.confirmPayment(f.invoice.getId(), today)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> invoices.delete(f.invoice.getId())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> invoices.update(f.invoice.getId(), new SupplierInvoice(), null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> invoices.unlink(f.first.getId(), f.firstOrder.getId(), f.invoice.getId()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> procurements.delete(f.first.getId(), f.firstOrder.getId())).isInstanceOf(IllegalStateException.class);
        assertThat(f.invoice.getPaidDate()).isEqualTo(paid);
    }

    private ru.yurch.engflow.service.AccountingService.Desk ledger(Fixture f, String delivery) {
        return context.getBean(ru.yurch.engflow.service.AccountingService.class).load(
                new AccountingService.Filter(f.first.getDesignation(), AccountingService.Category.valueOf(delivery), null, null, false, 1,
                        null, null));
    }

    @Test
    void submissionAndActualPaymentAreIndependent() {
        var f = fixture();
        f.invoice.setPaymentSubmittedDate(null);
        entities.flush();
        assertThat(ledger(f, "ALL").total()).isZero();
        assertThatThrownBy(() -> invoices.confirmPayment(f.invoice.getId(), LocalDate.now())).isInstanceOf(IllegalStateException.class);
        assertThat(f.invoice.getPaidDate()).isNull();
    }

    @Test
    void futurePaymentIsRejected() {
        var f = fixture();
        assertThatThrownBy(() -> invoices.confirmPayment(f.invoice.getId(), LocalDate.now().plusDays(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(f.invoice.getPaymentConfirmedAt()).isNull();
    }

    @Test
    void splitInvoicesHaveIndependentReceipts() {
        var f = fixture();
        f.firstBilled.setQuantity(BigDecimal.ONE);
        f.firstBilled.setDeliveryTermType(ru.yurch.engflow.model.DeliveryTermType.CALENDAR_DAYS);
        f.firstBilled.setDeliveryTermDays(2);
        f.firstBilled.setPlannedDeliveryDate(LocalDate.now().minusDays(1));
        entities.flush();
        var second = new SupplierInvoice();
        second.setInvoiceNumber("SPLIT");
        second.setInvoiceDate(LocalDate.now());

        second = invoices.create(f.first.getId(), f.firstOrder.getId(), second, null);
        var line = new SupplierInvoiceLine();
        line.setProcurementLine(f.firstLine);
        line.setQuantity(BigDecimal.ONE);
        invoices.addLine(f.first.getId(), f.firstOrder.getId(), second.getId(), line);
        invoices.submitForPayment(second.getId());
        entities.flush();
        assertThat(ledger(f, "DUE").total()).isEqualTo(2);
        assertThat(ledger(f, "OVERDUE").total()).isZero();
        invoices.confirmPayment(f.invoice.getId(), LocalDate.now());
        var input = delivery(f.firstBilled, "1");
        input.getLines().addAll(delivery(f.secondBilled, "2").getLines());
        var receipts = deliveries.create(f.invoice.getId(), null, input);
        entities.flush();
        assertThat(receipts).hasSize(2);
        assertThat(receipts.getFirst().getCreatedAt()).isEqualTo(receipts.getLast().getCreatedAt());
        assertThat(ledger(f, "COMPLETED").total()).isOne();
        invoices.confirmPayment(second.getId(), LocalDate.now());
        assertThat(ledger(f, "WAITING").total()).isOne();
        deliveries.create(second.getId(), null, delivery(invoices.lines(second.getId()).getFirst(), "1"));
        entities.flush();
        assertThat(ledger(f, "COMPLETED").total()).isEqualTo(2);
        assertThat(second.getPaymentConfirmedByName()).isEqualTo("Test administrator");
        assertThat(line.getPlannedDeliveryDate()).isNull();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentPaymentHasOnlyOneWinner() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        var f = tx.execute(status -> fixture());
        var first = tx.execute(status -> account("cash-a", UserRole.ACCOUNTANT));
        var second = tx.execute(status -> account("cash-b", UserRole.ACCOUNTANT));
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = List.of(first, second).stream().map(actor -> pool.submit(() -> {
                authenticate(actor);
                try {
                    start.await();
                    invoices.confirmPayment(f.invoice.getId(), LocalDate.now().minusDays(actor == first ? 1 : 2));
                    return actor.getId();
                } catch (IllegalStateException duplicate) {
                    return -1L;
                } finally {
                    org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
                }
            })).toList();
            start.countDown();
            var winners = List.of(results.getFirst().get(), results.getLast().get());
            var saved = invoices.find(f.invoice.getId());
            assertThat(winners).containsExactlyInAnyOrder(-1L, saved.getPaymentConfirmedById());
            assertThat(saved.getPaidDate())
                    .isEqualTo(LocalDate.now().minusDays(first.getId().equals(saved.getPaymentConfirmedById()) ? 1 : 2));
        }
    }

    @Autowired
    ContractService contracts;
    @Autowired
    ContractDemandService demand;

    private ContractService.Header header(String number) {
        var customer = supplier();
        customer.getRoles().add(OrganizationRole.CUSTOMER);
        entities.flush();
        return new ContractService.Header(number, LocalDate.now(), customer.getId(), "Заказ");
    }

    private ContractService.Terms terms(int units) {
        return new ContractService.Terms(units, LocalDate.now().plusMonths(3));
    }

    @Test
    void contractDemandUsesCatalogIdentityFreshAllocationsAndSeparateDrafts() {
        var f = fixture();
        Long first = f.first.getId();
        Long second = f.second.getId();
        var header = header("26-015");
        assertThat(contracts.forProject(first)).hasSize(1);
        Long one = contracts.create(first, header, terms(2));
        contracts.attach(second, one, terms(1));
        Long two = contracts.create(first, new ContractService.Header("26-016", LocalDate.now(), header.customerId(), null), terms(3));
        entities.flush();
        entities.clear();
        assertThat(contracts.forProject(first)).hasSize(3);
        var combined = demand.forContract(first, one, ContractStatus.DRAFT);
        assertThat(combined.units()).isEqualTo(3);
        assertThat(combined.products()).singleElement().satisfies(product -> {
            assertThat(product.required()).isEqualByComparingTo("6");
            assertThat(product.parts()).hasSize(2);
        });
        var ids = Set.of(one, two);
        assertThat(demand.forProject(first, ids, ContractStatus.DRAFT).products().getFirst().required()).isEqualByComparingTo("10");
        assertThat(demand.forProject(first, ids, ContractStatus.ACTIVE).products()).isEmpty();
        var item = entities.find(ProjectItem.class, f.firstLine.getProjectItem().getId());
        var catalog = item.getCatalogItem();
        catalog.setMeasurementUnit(units.findByName("м").orElseThrow());
        var section = new ProjectAssembly();
        section.setProject(item.getProject());
        section.setName("Корпус");
        entities.persist(section);
        var otherSection = new ProjectAssembly();
        otherSection.setProject(entities.find(Project.class, second));
        otherSection.setName("Корпус");
        entities.persist(otherSection);
        var otherItem = entities.find(ProjectItem.class, f.secondLine.getProjectItem().getId());
        otherItem.getAllocations().getFirst().setProjectAssembly(otherSection);
        for (String part : List.of("A", "B")) {
            var sub = new ProjectSubsection();
            sub.setProjectAssembly(section);
            sub.setDesignation(part);
            entities.persist(sub);
            var allocation = new ProjectItemAllocation();
            allocation.setProjectItem(item);
            allocation.setProjectAssembly(section);
            allocation.setProjectSubsection(sub);
            allocation.setAppliesFor("ИТ-" + part);
            allocation.setQuantity(new BigDecimal("0.3"));
            entities.persist(allocation);
            item.getAllocations().add(allocation);
        }
        entities.flush();
        entities.clear();
        var product = demand.forContract(first, one, ContractStatus.DRAFT).products().getFirst();
        assertThat(product.required()).isEqualByComparingTo("7.2");
        assertThat(product.parts()).allSatisfy(part -> assertThat(part.allocations().stream()
                .map(ContractDemandService.Allocation::required).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(part.required()));
        assertThat(product.parts().stream().flatMap(part -> part.allocations().stream()).map(ContractDemandService.Allocation::appliesFor))
                .contains("ИТ-A", "ИТ-B", null);
        assertThat(product.parts().stream().flatMap(part -> part.allocations().stream()).map(ContractDemandService.Allocation::assemblyId))
                .contains(section.getId(), otherSection.getId(), null);
        assertThat(contracts.summaries().get(first).active()).isOne();
        assertThat(invoices.lines(f.invoice.getId())).allSatisfy(l -> assertThat(l.getQuantity()).isEqualByComparingTo("2"));
        jdbc.update("update contract_lines set status='ACTIVE' where contract_id=?", one);
        jdbc.update("update contract_lines set status='CANCELLED' where contract_id=?", two);
        entities.clear();
        assertThat(demand.forProject(first, ids, ContractStatus.ACTIVE).units()).isEqualTo(2);
        assertThat(demand.forProject(first, ids, ContractStatus.DRAFT).units()).isZero();
        Long revision = contracts.details(first, one).getFirst().getContract().getRevision();
        assertThatThrownBy(() -> contracts.revise(first, one, revision, terms(5))).hasMessageContaining("черновую");
        assertThatThrownBy(() -> contracts.delete(first, one, revision)).hasMessageContaining("подготовке");
    }

    @Test
    void contractsCheckActualProjectAccessAndProtectSharedHeader() throws Exception {
        var lead = account("contract-lead", UserRole.LEAD_ENGINEER, UserRole.ACCOUNTANT);
        var owner = project("ENG-A", lead);
        var foreign = project("ENG-B");
        var customer = header("TEST");
        String base = "/projects/" + owner.getId() + "/contracts";
        String outside = "/projects/" + foreign.getId() + "/contracts";
        var principal = AppPrincipal.from(lead);
        mvc.perform(post(base).with(user(principal)).with(csrf()).param("customerId", customer.customerId().toString())
                .param("number", "TEST").param("contractDate", "2026-02-01").param("quantity", "2")
                .param("dueDate", "2027-01-01").param("status", "ACTIVE")).andExpect(status().is3xxRedirection());
        admin();
        var row = contracts.forProject(owner.getId()).getFirst();
        var contract = row.getContract();
        Long id = contract.getId();
        assertThat(contract.getCreatedById()).isEqualTo(lead.getId());
        assertThat(row.getStatus()).isEqualTo(ContractStatus.DRAFT);
        mvc.perform(post(outside + "/attach").with(user(principal)).with(csrf()).param("contractId", id.toString()))
                .andExpect(status().isForbidden());
        admin();
        contracts.attach(foreign.getId(), id, terms(1));
        entities.flush();
        String path = base + "/" + id;
        mvc.perform(post(path + "/header").with(user(principal)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(outside + "/" + id + "/line").with(user(principal)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(path + "/delete").with(user(principal)).with(csrf())).andExpect(status().isForbidden());
        admin();
        mvc.perform(get(path).with(user(principal))).andExpect(redirectedUrl("/contracts/" + id));
        assertThat(mvc.perform(get("/contracts/" + id).with(user(principal))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString())
                .contains("Редактировать проект").doesNotContain("Изменить общие реквизиты", "Удалить черновик");
        for (var role : List.of(UserRole.USER, UserRole.ACCOUNTANT)) {
            admin();
            var observer = AppPrincipal.from(account("reader-" + role.name().toLowerCase(java.util.Locale.ROOT), role));
            assertThat(
                    mvc.perform(get("/contracts/" + id).with(user(observer))).andExpect(status().isOk()).andReturn().getResponse()
                            .getContentAsString())
                    .contains("ENG-B", "TEST").doesNotContain("Редактировать проект", "Удалить черновик");
            mvc.perform(post(base).with(csrf()).with(user(observer))).andExpect(status().isForbidden());
        }
        admin();
        Long revision = contract.getRevision();
        authenticate(lead);
        contracts.revise(owner.getId(), id, revision, terms(4));
        entities.flush();
        assertThat(row.getQuantity()).isEqualTo(4);
        assertThatThrownBy(() -> contracts.revise(owner.getId(), id, revision, terms(8))).hasMessageContaining("изменён");
        assertThatThrownBy(() -> contracts.change(owner.getId(), id, contract.getRevision(), customer))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void invalidTermsAndDuplicateMembershipCannotAffectProject() throws Exception {
        var project = project("CONTRACT-CHECK");
        Long pid = project.getId();
        var header = header("TEST");
        var principal = AppPrincipal.from(users.findByUsername("test-admin").orElseThrow());
        for (String quantity : List.of("0", "-1", "1.5")) {
            mvc.perform(post("/projects/" + pid + "/contracts").with(user(principal)).with(csrf()).param("quantity", quantity)
                    .param("customerId", header.customerId().toString()).param("number", "X")
                    .param("contractDate", "2026-01-01").param("dueDate", "2027-01-01"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash().attributeExists("errorMessage"));
            admin();
            assertThat(contracts.forProject(pid)).isEmpty();
        }
        Long id = contracts.create(pid, header, terms(1));
        entities.flush();
        assertThatThrownBy(() -> contracts.attach(pid, id, terms(2))).hasMessageContaining("уже входит");
        assertThat(contracts.candidates(pid)).noneMatch(c -> c.getId().equals(id));
        assertThatThrownBy(() -> jdbc.update("delete from projects where id=?", pid))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("delete from organizations where id=?", header.customerId()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        contracts.delete(pid, id, 0L);
        entities.flush();
        assertThat(contracts.forProject(pid)).isEmpty();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentContractAttachmentAndEditsAreSerialized() throws Exception {
        admin();
        var tx = new TransactionTemplate(transactionManager);
        var ids = tx.execute(status -> {
            var a = project("RACE-CT-A");
            var b = project("RACE-CT-B");
            Long id = contracts.create(a.getId(), header("RACE-CT"), terms(2));
            return List.of(a.getId(), b.getId(), id);
        });
        Long project = ids.get(1);
        Long contract = ids.getLast();
        Runnable attach = () -> contracts.attach(project, contract, terms(1));
        assertThat(race(attach, attach)).containsExactlyInAnyOrder(true, false);
        var rows = contracts.details(project, contract);
        assertThat(rows).hasSize(2);
        Long version = rows.getFirst().getContract().getRevision();
        Runnable change = () -> contracts.revise(project, contract, version, terms(4));
        assertThat(race(change, change)).containsExactlyInAnyOrder(true, false);
    }

    @Test
    void diagnosticsAndDemandKeepDifferentCatalogIdsAndProjectsSeparate() throws Exception {
        var first = project("DIAG-A");
        var second = project("DIAG-B");
        var supplier = supplier();
        var a = item("Первый");
        var b = item("Второй");
        var one = line(first, order(first, supplier), a);
        var two = line(second, order(second, supplier), b);
        var header = header("QA-DIAG");
        Long id = contracts.create(first.getId(), header, terms(2));
        contracts.attach(second.getId(), id, terms(1));
        entities.flush();
        assertThat(demand.forContract(first.getId(), id, ContractStatus.DRAFT).products())
                .extracting(ContractDemandService.Product::catalogId).containsExactlyInAnyOrder(a.getId(), b.getId());
        var sql = java.nio.file.Files.readString(Path.of("docs/contract-diagnostics.sql"));
        assertThat(jdbc.query(sql, (rs, n) -> rs.getLong("id"))).contains(first.getId(), second.getId());
        assertThat(one.getRequestedQuantity()).isEqualByComparingTo(two.getRequestedQuantity());
        var directory = context.getBean(ru.yurch.engflow.service.DirectoryLifecycleService.class);
        var orgs = ru.yurch.engflow.service.DirectoryLifecycleService.Directory.ORGANIZATIONS;
        assertThat(directory.preview(orgs, List.of(header.customerId())).getDeletable()).isZero();
        var duplicate = header("QA-DIAG");
        contracts.create(first.getId(), duplicate, terms(1));
        entities.flush();
        var selection = List.of(header.customerId(), duplicate.customerId());
        assertThat(directory.mergePreview(orgs, selection, header.customerId()).conflicts()).isNotEmpty();
    }

    @Test
    void contractFormCreatesAndActivatesAtomically() throws Exception {
        var principal = AppPrincipal.from(users.findByUsername("test-admin").orElseThrow());
        var header = header("FORM32");
        mvc.perform(post("/projects").with(user(principal)).with(csrf())
                .param("designation", "FORM-32").param("name", "Test").param("edits[0].number", "FORM32")
                .param("edits[0].customerId", header.customerId().toString()).param("edits[0].date", "2026-02-01")
                .param("edits[0].deadline", "2027-02-01").param("edits[0].units", "3"))
                .andExpect(status().is3xxRedirection());
        admin();
        var row = contracts.all().stream().filter(l -> l.getContract().getNumber().equals("FORM32")).findFirst().orElseThrow();
        Long pid = row.getProject().getId();
        assertThat(row.getQuantity()).isEqualTo(3);
        mvc.perform(post("/projects/" + pid).with(user(principal)).with(csrf()).param("designation", "FORM-32")
                .param("name", "Test").param("edits[0].id", row.getContract().getId().toString()).param("edits[0].revision", "0")
                .param("edits[0].action", "activate").param("edits[0].units", "3").param("edits[0].deadline", "2027-02-01"))
                .andExpect(status().is3xxRedirection());
        admin();
        assertThat(contracts.summaries().get(pid).active()).isEqualTo(3);
        assertThatThrownBy(() -> row.revise(9, LocalDate.now())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void activeContractCanBeSelectedAndAttachedToAnotherProjectFromProjectForm() throws Exception {
        var lead = account("lead-contract-attach", UserRole.LEAD_ENGINEER);
        var first = project("ATTACH-ACTIVE-FIRST");
        var second = project("ATTACH-ACTIVE-SECOND", lead);
        var id = contracts.create(first.getId(), header("ACTIVE-SHARED-ATTACH"), terms(3));
        var firstLine = contracts.details(first.getId(), id).getFirst();
        firstLine.activate();
        entities.flush();
        var principal = AppPrincipal.from(lead);
        String path = "/projects/" + second.getId();
        String form = mvc.perform(get(path + "/edit").with(user(principal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(form).contains("Выбрать существующий", "ACTIVE-SHARED-ATTACH", first.getDesignation())
                .doesNotContain("Нет доступных договоров для присоединения проекта.");

        mvc.perform(post(path).with(user(principal)).with(csrf())
                .param("designation", second.getDesignation()).param("name", second.getName())
                .param("edits[0].existing", id.toString()).param("edits[0].units", "2")
                .param("edits[0].deadline", "2027-02-01"))
                .andExpect(redirectedUrl(path));
        admin();
        var rows = contracts.details(second.getId(), id);
        assertThat(rows).hasSize(2);
        assertThat(firstLine.getQuantity()).isEqualTo(3);
        assertThat(firstLine.getStatus()).isEqualTo(ContractStatus.ACTIVE);
        var added = rows.stream().filter(l -> l.getProject().getId().equals(second.getId())).findFirst().orElseThrow();
        assertThat(added.getQuantity()).isEqualTo(2);
        assertThat(added.getStatus()).isEqualTo(ContractStatus.DRAFT);
        assertThat(contracts.candidates(second.getId())).noneMatch(c -> c.getId().equals(id));
        assertThatThrownBy(() -> contracts.attach(second.getId(), id, terms(4))).hasMessageContaining("уже входит");
    }

    @Test
    void preliminaryInvoiceNeedsExplicitAssignmentWithoutRescaling() {
        var project = project("PRE-32");
        var supplier = supplier();
        var order = new Procurement();
        order.setSupplier(supplier);
        var saved = procurements.create(project.getId(), order);
        var pl = line(project, saved, item("Preliminary"));
        var invoice = new SupplierInvoice();
        invoice.setInvoiceNumber("PRE");
        invoice.setInvoiceDate(LocalDate.now());
        var document = invoices.create(project.getId(), saved.getId(), invoice, null);
        billed(project, saved, pl, document);
        assertThatThrownBy(() -> invoices.submitForPayment(document.getId())).hasMessageContaining("нет действующего договора");
        assertThat(document.getPaymentSubmittedDate()).isNull();
        var id = contracts.create(project.getId(), header("PRE-32"), terms(3));
        var row = contracts.details(project.getId(), id).getFirst();
        row.activate();
        entities.flush();
        procurements.bindContract(project.getId(), saved.getId(), row.getId());
        entities.flush();
        invoices.submitForPayment(document.getId());
        entities.flush();
        var product = demand.calculate(Set.of(row.getId())).products().getFirst();
        assertThat(product.required()).isEqualByComparingTo("6");
        assertThat(product.balance().ordered()).isEqualByComparingTo("2");
        assertThat(product.balance().unplanned()).isEqualByComparingTo("4");
        assertThatThrownBy(() -> procurements.bindContract(project.getId(), saved.getId(), row.getId()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void surplusDoesNotHideAnotherContractsShortage() {
        var f = fixture();
        f.firstLine.getProjectItem().getAllocations().getFirst().setQuantity(BigDecimal.ONE);
        var id = contracts.create(f.first.getId(), header("SECOND32"), terms(3));
        var row = contracts.details(f.first.getId(), id).getFirst();
        row.activate();
        entities.flush();
        var result = demand.calculate(Set.of(row.getId(), f.firstOrder.getContractLineId()));
        var balance = result.products().getFirst().balance();
        assertThat(balance.excess()).isEqualByComparingTo("1");
        assertThat(balance.unordered()).isEqualByComparingTo("3");
    }

    @Test
    void contractWorkspaceCreatesMultiplePurchasesAndReceivesSharedInvoice() throws Exception {
        var lead = account("batch-lead", UserRole.LEAD_ENGINEER);
        var first = project("BATCH-FIRST", lead);
        var second = project("BATCH-SECOND");
        var supplier = supplier();
        var catalogItem = item("Batch part");
        var link = new ru.yurch.engflow.model.ItemSupplier();
        link.setCatalogItem(catalogItem);
        link.setSupplier(supplier);
        entities.persist(link);
        catalogItem.getItemSuppliers().add(link);
        var one = engineeringItem(first, catalogItem);
        var two = engineeringItem(second, catalogItem);
        Long contract = contracts.create(first.getId(), header("BATCH-SHARED"), terms(3));
        contracts.attach(second.getId(), contract, terms(2));
        var members = contracts.details(contract);
        members.forEach(ru.yurch.engflow.model.ContractLine::activate);
        Long a = members.stream().filter(l -> l.getProject().getId().equals(first.getId())).findFirst().orElseThrow().getId();
        Long b = members.stream().filter(l -> l.getProject().getId().equals(second.getId())).findFirst().orElseThrow().getId();
        entities.flush();
        var adminPrincipal = AppPrincipal.from(users.findByUsername("test-admin").orElseThrow());
        String base = "/contracts/" + contract;
        mvc.perform(get("/projects/" + first.getId() + "/contracts/" + contract)).andExpect(redirectedUrl(base));
        mvc.perform(get("/projects/" + second.getId() + "/contracts/" + contract)).andExpect(redirectedUrl(base));
        String contractHtml = mvc.perform(get(base + "/configuration")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(contractHtml).contains("Договор № BATCH-SHARED", "Batch part", "BATCH-FIRST", "BATCH-SECOND")
                .doesNotContain("Ответственные инженеры:");
        var filtered = mvc.perform(get(base + "/configuration").param("paths", first.getId() + ":0:0"))
                .andExpect(status().isOk()).andReturn();
        var filterView = (ru.yurch.engflow.service.CalculatedConfigurationService.View) filtered.getModelAndView().getModel()
                .get("configuration");
        assertThat(filterView.rows()).hasSize(1);
        assertThat(filterView.rows().getFirst().visible()).isEqualByComparingTo("6");
        assertThat(filterView.rows().getFirst().product().required()).isEqualByComparingTo("6");
        assertThat(filterView.rows().getFirst().parts()).hasSize(1);
        admin();
        Long another = contracts.create(first.getId(), header("BATCH-ANOTHER"), terms(1));
        var anotherLine = contracts.details(another).getFirst();
        anotherLine.activate();
        entities.flush();
        var projectView = mvc.perform(get("/projects/" + first.getId() + "/configuration")
                .param("contractLineIds", a + "," + anotherLine.getId())).andExpect(status().isOk()).andReturn();
        var projectDemand = (ru.yurch.engflow.service.CalculatedConfigurationService.View) projectView.getModelAndView()
                .getModel().get("configuration");
        assertThat(projectDemand.rows().getFirst().product().required()).isEqualByComparingTo("8");
        String firstOnly = mvc.perform(get(base + "/configuration").param("contractLineIds", a.toString())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(firstOnly).contains(base + "/procurements?contractLineIds=" + a);
        mvc.perform(get(base + "/configuration").param("contractLineIds", "")).andExpect(status().isOk());
        mvc.perform(get(base + "/configuration").param("contractLineIds", "9999999")).andExpect(status().isBadRequest());
        for (String tab : List.of("procurements", "material-transfers", "laser-cutting", "acts")) {
            mvc.perform(get(base + "/" + tab)).andExpect(status().isOk());
        }
        String choiceA = a + ":" + one.getId() + ":" + one.getAllocations().getFirst().getId();
        String choiceB = b + ":" + two.getId() + ":" + two.getAllocations().getFirst().getId();
        String scope = a + "," + b;
        mvc.perform(post("/configuration/purchase-plan").with(user(AppPrincipal.from(lead))).with(csrf())
                .param("contractId", contract.toString()).param("scope", scope)
                .param("selection", choiceA, choiceB).param("returnUrl", base + "/configuration"))
                .andExpect(status().isForbidden());

        var session = new org.springframework.mock.web.MockHttpSession();
        var preview = mvc.perform(post("/configuration/purchase-plan").session(session).with(user(adminPrincipal)).with(csrf())
                .param("contractId", contract.toString()).param("scope", scope)
                .param("selection", choiceA, choiceB).param("returnUrl", base + "/configuration"))
                .andExpect(status().isOk()).andReturn();
        String token = (String) preview.getModelAndView().getModel().get("token");
        assertThat(token).isNotBlank();
        var result = mvc.perform(post("/configuration/purchase-plan/confirm").session(session).with(user(adminPrincipal)).with(csrf())
                .param("token", token).param("supplierId", supplier.getId().toString()).param("quantities", "2", "2"))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).contains("Создано закупок: 2");
        admin();
        var firstOrder = procurements.findByProject(first.getId()).getFirst();
        var secondOrder = procurements.findByProject(second.getId()).getFirst();
        var firstLine = procurements.lines(firstOrder.getId()).getFirst();
        var secondLine = procurements.lines(secondOrder.getId()).getFirst();
        assertThat(firstOrder.getContractLineId()).isEqualTo(a);
        assertThat(secondOrder.getContractLineId()).isEqualTo(b);
        mvc.perform(post("/configuration/purchase-plan/confirm").session(session).with(user(adminPrincipal)).with(csrf())
                .param("token", token).param("supplierId", supplier.getId().toString()).param("quantities", "2", "2"))
                .andExpect(status().isOk());
        admin();
        assertThat(procurements.findByProject(first.getId())).hasSize(1);
        assertThat(procurements.findByProject(second.getId())).hasSize(1);
        assertThat(demand.calculate(Set.of(a, b)).products().getFirst().flow().unrequested()).isEqualByComparingTo("10");
        procurements.markRfqSent(first.getId(), firstOrder.getId());
        procurements.markRfqSent(second.getId(), secondOrder.getId());
        entities.flush();
        assertThat(demand.calculate(Set.of(a, b)).products().getFirst().flow().awaitingInvoice()).isEqualByComparingTo("4");
        SupplierInvoice invoice = new SupplierInvoice();
        invoice.setInvoiceNumber("BATCH-ONE");
        invoice.setInvoiceDate(LocalDate.now());
        invoice = invoices.create(first.getId(), firstOrder.getId(), invoice, null);
        var firstBilled = billed(first, firstOrder, firstLine, invoice);
        var secondBilled = billed(second, secondOrder, secondLine, invoice);
        invoices.submitForPayment(invoice.getId());
        invoices.confirmPayment(invoice.getId(), LocalDate.now());
        deliveries.create(invoice.getId(), null, delivery(firstBilled, "2"));
        deliveries.create(invoice.getId(), null, delivery(secondBilled, "1"));
        entities.flush();
        var product = demand.calculate(Set.of(a, b)).products().getFirst();
        assertThat(product.required()).isEqualByComparingTo("10");
        assertThat(product.balance().received()).isEqualByComparingTo("3");
        assertThat(product.balance().missing()).isEqualByComparingTo("7");
        assertThat(product.flow().unrequested()).isEqualByComparingTo("6");
        assertThat(product.flow().awaitingInvoice()).isZero();
        assertThat(product.flow().awaitingDelivery()).isEqualByComparingTo("1");
        assertThat(product.flow().forWorkshop()).isZero();
        String scoped = base + "/configuration";
        var combined = quickView(scoped, scope, "DELIVERY", "Batch part");
        assertThat(combined.rows()).hasSize(1);
        assertThat(combined.rows().getFirst().parts()).hasSize(2);
        assertThat(combined.counts()).containsEntry(QuickFilter.UNREQUESTED, 1)
                .containsEntry(QuickFilter.DELIVERY, 1)
                .containsEntry(QuickFilter.WORKSHOP, 0);
        assertThat(quickView(scoped, a.toString(), "DELIVERY", "Batch part").rows()).isEmpty();
        assertThat(quickView(scoped, scope, "DELIVERY", "Absent product").counts().values()).containsOnly(0);
        assertThat(quickView("/projects/" + first.getId() + "/configuration", a + "," + anotherLine.getId(),
                "UNREQUESTED", "Batch part").rows()).hasSize(1);
        String refreshed = mvc.perform(get(base + "/configuration").with(user(adminPrincipal))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String paintedParent = "configuration-parent calculated-status-row procurement-";
        String paintedChild = "calculated-child calculated-status-row d-none procurement-partial-received";
        assertThat(refreshed).contains(paintedChild, "Получено:").doesNotContain(paintedParent);
        String projectPath = "/projects/" + first.getId() + "/configuration";
        String single = mvc.perform(get(projectPath).with(user(adminPrincipal)).param("contractLineIds", a.toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(single).contains(paintedParent + "partial-received", paintedChild);
        String multiple = mvc.perform(get(projectPath).with(user(adminPrincipal))
                .param("contractLineIds", a + "," + anotherLine.getId()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(multiple).contains(paintedChild).doesNotContain(paintedParent);
        String unit = mvc.perform(get(projectPath).with(user(adminPrincipal))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(unit).contains("configuration-parent").doesNotContain("calculated-status-row", "procurement-partial-received");

        admin();
        var section = new ProjectAssembly();
        section.setProject(first);
        section.setName("Комплект");
        entities.persist(section);
        var subsection = new ProjectSubsection();
        subsection.setProjectAssembly(section);
        subsection.setDesignation("Сборка");
        entities.persist(subsection);
        var allocation = entities.find(ProjectItemAllocation.class, one.getAllocations().getFirst().getId());
        allocation.setProjectAssembly(section);
        allocation.setProjectSubsection(subsection);
        allocation.setAppliesFor("ИТ-СБ");
        allocation.setNotes("Примечание к распределению");
        entities.flush();
        var workshop = quickView(scoped, scope, "WORKSHOP", "Batch part");
        assertThat(workshop.counts()).containsEntry(QuickFilter.WORKSHOP, 1).containsEntry(QuickFilter.DELIVERY, 1);
        assertThat(workshop.rows().getFirst().product().flow().forWorkshop()).isEqualByComparingTo("2");

        admin();
        for (boolean confirmed : List.of(true, false)) {
            var act = new ru.yurch.engflow.model.TransferAct();
            act.setNumber(confirmed ? 501 : 502);
            act.setYear(2099);
            act.setProject(first);
            act.assignContract(entities.find(ru.yurch.engflow.model.ContractLine.class, a));
            act.setDeliveredBy("Сдал");
            act.setReceivedBy("Принял");
            act.setTransferred(confirmed);
            var line = new ru.yurch.engflow.model.TransferActItem();
            line.setTransferAct(act);
            line.setProjectItemAllocation(allocation);
            line.setQuantity(BigDecimal.ONE);
            act.getItems().add(line);
            entities.persist(act);
        }
        entities.flush();
        String engineeringWithTransfer = mvc.perform(get(projectPath).with(user(adminPrincipal))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(engineeringWithTransfer).contains("Примечание к распределению").doesNotContain("В цехе 2", "В цехе 1 /");
        assertThat(org.springframework.util.StringUtils.countOccurrencesOf(engineeringWithTransfer, "В цехе 1")).isEqualTo(4);

        String singleWithTransfer = mvc.perform(get(projectPath).with(user(adminPrincipal)).param("contractLineIds", a.toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(org.springframework.util.StringUtils.countOccurrencesOf(singleWithTransfer, "В цехе 1 / 6")).isEqualTo(5);
        assertThat(singleWithTransfer).contains("/procurements?contractLineId=" + a, "/transfer-acts?contractLineId=" + a,
                "data-apply-filter", "workshop-incomplete").doesNotContain("В цехе 2 / 6");

        String multipleWithTransfer = mvc.perform(get(projectPath).with(user(adminPrincipal))
                .param("contractLineIds", a + "," + anotherLine.getId())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(multipleWithTransfer).contains("В цехе 1 / 8", "В цехе 1 / 6", "В цехе 0 / 2");

        admin();
        entities.flush();
        jdbc.update("update contract_lines set status='COMPLETED',completion_date=current_date where id=?", b);
        entities.clear();
        var activeDocuments = mvc.perform(get(base + "/procurements").with(user(adminPrincipal)))
                .andExpect(status().isOk()).andReturn().getModelAndView().getModel();
        assertThat((List<?>) activeDocuments.get("documents")).hasSize(1);
        var historicalDocuments = mvc.perform(get(base + "/procurements").with(user(adminPrincipal)).param("history", "true"))
                .andExpect(status().isOk()).andReturn().getModelAndView().getModel();
        assertThat((List<?>) historicalDocuments.get("documents")).hasSize(2);
        assertThat((List<?>) historicalDocuments.get("editableLines")).isEmpty();
    }

    @Test
    void engineeringNormKeepsProjectTransfersSeparate() throws Exception {
        var first = project("UNIT-38");
        var one = engineeringItem(first, item("Part-38"));
        var contract = contracts.create(first.getId(), header("SCOPE-76"), terms(2));
        var member = contracts.details(contract).getFirst();
        member.activate();
        Long a = member.getId();
        entities.flush();
        var section = new ProjectAssembly();
        section.setProject(first);
        section.setName("Комплект");
        entities.persist(section);
        var subsection = new ProjectSubsection();
        subsection.setProjectAssembly(section);
        subsection.setDesignation("Сборка");
        entities.persist(subsection);
        var allocation = entities.find(ProjectItemAllocation.class, one.getAllocations().getFirst().getId());
        allocation.setProjectAssembly(section);
        allocation.setProjectSubsection(subsection);
        allocation.setAppliesFor("ИТ-СБ");
        allocation.setQuantity(new BigDecimal("38"));
        allocation.setNotes("Примечание к распределению");
        entities.flush();
        var act = new ru.yurch.engflow.model.TransferAct();
        act.setNumber(503);
        act.setYear(2099);
        act.setProject(first);
        act.assignContract(entities.find(ru.yurch.engflow.model.ContractLine.class, a));
        act.setDeliveredBy("Сдал");
        act.setReceivedBy("Принял");
        act.setTransferred(true);
        var line = new ru.yurch.engflow.model.TransferActItem();
        line.setTransferAct(act);
        line.setProjectItemAllocation(allocation);
        line.setQuantity(new BigDecimal("51"));
        act.getItems().add(line);
        entities.persist(act);
        entities.flush();
        String path = "/projects/" + first.getId() + "/configuration";
        String engineering = mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(engineering).contains(">38<", "Примечание к распределению", "В цехе 51").doesNotContain("В цехе 51 /");
        String operational = mvc.perform(get(path).param("contractLineId", a.toString())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(operational).contains("В цехе 51 / 76").doesNotContain("В цехе 51 / 38");
    }

    private View quickView(
            String path,
            String scope,
            String quick,
            String search) throws Exception {
        var result = mvc.perform(get(path).param("contractLineIds", scope).param("quick", quick).param("search", search))
                .andExpect(status().isOk()).andReturn();
        return (View) result.getModelAndView().getModel().get("configuration");
    }

    private ProjectItem engineeringItem(Project project, CatalogItem catalog) {
        ProjectItem item = new ProjectItem();
        item.setProject(project);
        item.setCatalogItem(catalog);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(item);
        allocation.setQuantity(new BigDecimal("2"));
        item.getAllocations().add(allocation);
        entities.persist(item);
        entities.flush();
        return item;
    }

    @Test
    void filteredAllocationSuggestsOnlySelectedNeedAndRejectsStalePreview() {
        var project = project("PARTIAL-ALLOC-BATCH");
        var supplier = supplier();
        var product = item("Filtered batch part");
        var source = engineeringItem(project, product);
        var assembly = new ru.yurch.engflow.model.ProjectAssembly();
        assembly.setName("Vacuum");
        assembly.setProject(project);
        entities.persist(assembly);
        var subsection = new ru.yurch.engflow.model.ProjectSubsection();
        subsection.setProjectAssembly(assembly);
        subsection.setDesignation("CHAMBER");
        entities.persist(subsection);
        var allocation = source.getAllocations().getFirst();
        allocation.setQuantity(BigDecimal.ONE);
        var detailed = new ProjectItemAllocation();
        detailed.setProjectItem(source);
        detailed.setProjectAssembly(assembly);
        detailed.setProjectSubsection(subsection);
        detailed.setAppliesFor("COVER");
        detailed.setQuantity(BigDecimal.ONE);
        source.getAllocations().add(detailed);
        entities.persist(detailed);
        Long contract = contracts.create(project.getId(), header("FILTERED-CONTRACT"), terms(4));
        var member = contracts.details(contract).getFirst();
        member.activate();
        entities.flush();
        var input = new Procurement();
        input.setSupplier(supplier);
        input.setContractLineId(member.getId());
        var order = procurements.create(project.getId(), input);
        var requested = new ProcurementLine();
        requested.setProjectItem(source);
        requested.setRequestedQuantity(new BigDecimal("3"));
        var row = procurements.addLine(project.getId(), order.getId(), requested, true);
        entities.flush();

        var configuration = context.getBean(ru.yurch.engflow.service.CalculatedConfigurationService.class);
        var filter = new ru.yurch.engflow.service.CalculatedConfigurationService.Filter(null, null, null, null, null,
                null, null, List.of(project.getId() + ":" + assembly.getId() + ":" + subsection.getId()), null, null);
        var part = configuration.view(List.of(member), ContractStatus.ACTIVE, filter).rows().getFirst().parts().getFirst();
        assertThat(part.visible()).isEqualByComparingTo("4");
        assertThat(part.source().required()).isEqualByComparingTo("8");
        assertThat(part.source().balance().planned()).isEqualByComparingTo("3");
        assertThat(part.suggested()).isEqualByComparingTo("4");

        var batch = context.getBean(ru.yurch.engflow.service.BatchProcurementService.class);
        var selection = new ru.yurch.engflow.service.BatchProcurementService.Selection(project.getId(), null, Set.of(member.getId()),
                List.of(part.selection()));
        var preview = batch.plan(selection);
        assertThat(preview.getFirst().remaining()).isEqualByComparingTo("5");
        assertThat(preview.getFirst().suggested()).isEqualByComparingTo("4");
        procurements.updateLineQuantity(project.getId(), order.getId(), row.getId(), new BigDecimal("5"));
        entities.flush();
        assertThatThrownBy(() -> batch.create(selection, preview, List.of(new BigDecimal("4")), supplier.getId(), true))
                .hasMessageContaining("изменились");
        assertThat(procurements.findByProject(project.getId())).hasSize(1);
    }

    @Test
    void sharedInvoiceCostsFollowSelectedContractLinesOnce() {
        var f = fixture();
        var first = f.firstOrder.getContractLineId();
        var second = f.secondOrder.getContractLineId();
        f.firstBilled.setUnitPrice(BigDecimal.TEN);
        entities.flush();
        var subtotal = invoices.contractCosts(List.of(first, first));
        assertThat(subtotal.totals().get(f.invoice.getCurrencyCode())).isEqualByComparingTo("20");
        assertThat(subtotal.missingPriceLines()).isZero();
        assertThat(invoices.contractCosts(List.of(first, second)).missingPriceLines()).isOne();
        assertThat(invoices.contractCosts(List.of(second)).totals()).isEmpty();
    }

    private Fixture fixture() {
        String suffix = java.util.UUID.randomUUID().toString().substring(0, 8);
        AppUser lead = account("lead-a-" + suffix, UserRole.LEAD_ENGINEER);
        AppUser other = account("lead-b-" + suffix, UserRole.LEAD_ENGINEER);
        Project first = project("SEC-FIRST-" + suffix, lead);
        Project second = project("SEC-SECOND-" + suffix, other);
        Organization supplier = supplier();
        CatalogItem item = item("Security part");
        Procurement firstOrder = order(first, supplier);
        Procurement secondOrder = order(second, supplier);
        ProcurementLine firstLine = line(first, firstOrder, item);
        ProcurementLine secondLine = line(second, secondOrder, item);
        SupplierInvoice invoice = new SupplierInvoice();
        invoice.setInvoiceNumber("SEC-SHARED");
        invoice.setInvoiceDate(LocalDate.now());
        invoice = invoices.create(first.getId(), firstOrder.getId(), invoice,
                new MockMultipartFile("file", "invoice.pdf", "application/pdf", new byte[]{1, 2, 3}));
        SupplierInvoiceLine firstBilled = billed(first, firstOrder, firstLine, invoice);
        SupplierInvoiceLine secondBilled = billed(second, secondOrder, secondLine, invoice);
        invoices.submitForPayment(invoice.getId());
        entities.flush();
        return new Fixture(lead, first, second, firstOrder, secondOrder, firstLine, secondLine, invoice, firstBilled, secondBilled);
    }

    private record Fixture(AppUser lead, Project first, Project second, Procurement firstOrder, Procurement secondOrder,
            ProcurementLine firstLine, ProcurementLine secondLine, SupplierInvoice invoice,
            SupplierInvoiceLine firstBilled, SupplierInvoiceLine secondBilled) {
    }

    private AppUser account(String username, UserRole... roles) {
        AppUser user = new AppUser();
        user.setUsername(username);
        user.setFullName("Employee " + username);
        user.setPasswordHash(passwords.encode("Long-test-password!"));
        user.setRoles(new java.util.HashSet<>(Set.of(roles)));
        return users.saveAndFlush(user);
    }

    private Project project(String designation, AppUser... engineers) {
        Project project = new Project();
        project.setName("Security project");
        project.setDesignation(designation);
        project.setResponsibleEngineerIds(
                java.util.Arrays.stream(engineers).map(AppUser::getId).collect(java.util.stream.Collectors.toSet()));
        Project saved = projects.create(project);
        entities.flush();
        return saved;
    }

    private Organization supplier() {
        Organization supplier = new Organization();
        supplier.setName("Security supplier");
        supplier.getRoles().add(OrganizationRole.SUPPLIER);
        entities.persist(supplier);
        return supplier;
    }

    private CatalogItem item(String name) {
        CatalogItem item = new CatalogItem();
        item.setName(name);
        item.setMeasurementUnit(units.findByName("шт.").orElseThrow());
        return catalog.create(item);
    }

    private Procurement order(Project project, Organization supplier) {
        Procurement order = new Procurement();
        order.assignContract(ru.yurch.engflow.TestContract.active(contractManager, project));
        order.setSupplier(supplier);
        return procurements.create(project.getId(), order);
    }

    private ProcurementLine line(Project project, Procurement order, CatalogItem catalog) {
        ProjectItem item = new ProjectItem();
        item.setProject(project);
        item.setCatalogItem(catalog);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setProjectItem(item);
        allocation.setQuantity(new BigDecimal("2"));
        item.getAllocations().add(allocation);
        entities.persist(item);
        entities.flush();
        ProcurementLine line = new ProcurementLine();
        line.setProjectItem(item);
        line.setRequestedQuantity(new BigDecimal("2"));
        return procurements.addLine(project.getId(), order.getId(), line, true);
    }

    private SupplierInvoiceLine billed(Project project, Procurement order, ProcurementLine line, SupplierInvoice invoice) {
        SupplierInvoiceLine billed = new SupplierInvoiceLine();
        billed.setProcurementLine(line);
        billed.setQuantity(new BigDecimal("2"));
        return invoices.addLine(project.getId(), order.getId(), invoice.getId(), billed);
    }

    private SupplierDelivery delivery(SupplierInvoiceLine line, String quantity) {
        SupplierDelivery delivery = new SupplierDelivery();
        delivery.setReceivedDate(LocalDate.now());
        SupplierDeliveryLine received = new SupplierDeliveryLine();
        received.setSupplierInvoiceLine(line);
        received.setQuantity(new BigDecimal(quantity));
        delivery.getLines().add(received);
        return delivery;
    }

    private MockHttpServletRequestBuilder projectPost(Project project, String name) {
        return post("/projects/" + project.getId()).with(csrf()).param("designation", project.getDesignation()).param("name", name);
    }

    private MockHttpServletRequestBuilder receiptPost(SupplierInvoiceLine line, String quantity) {
        return post("/invoices/" + line.getSupplierInvoice().getId() + "/deliveries").with(csrf())
                .param("receivedDate", LocalDate.now().toString())
                .param("lines[0].supplierInvoiceLine.id", line.getId().toString()).param("lines[0].quantity", quantity);
    }

    private String deliveryPath(Project project, Procurement order) {
        return "/projects/" + project.getId() + "/procurements/" + order.getId() + "/deliveries";
    }

    private MockHttpSession login(String username, String password, MockHttpSession session) throws Exception {
        org.springframework.security.test.context.TestSecurityContextHolder.clearContext();
        return (MockHttpSession) mvc
                .perform(post("/login").session(session).with(csrf()).param("username", username).param("password", password))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated()
                        .withUsername(username))
                .andReturn().getRequest().getSession(false);
    }

    private void admin() {
        authenticate(users.findByUsername("test-admin").orElseThrow());
    }

    private void authenticate(AppUser user) {
        AppPrincipal principal = AppPrincipal.from(user);
        org.springframework.security.test.context.TestSecurityContextHolder.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
    }
}
