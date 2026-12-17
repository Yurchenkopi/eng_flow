package ru.yurch.engflow.security;

import jakarta.persistence.EntityManager;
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
    void engineerResponsibleForAllInvoiceProjectsCanChangeHeaderAndSubmitWithServerAuthorship() throws Exception {
        Fixture fixture = fixture();
        fixture.second.getResponsibleEngineerIds().add(fixture.lead.getId());
        fixture.second.getResponsibleEngineerIds().addAll(fixture.second.getResponsibleEngineers().stream()
                .map(AppUser::getId).toList());
        projects.update(fixture.second.getId(), fixture.second);
        entities.flush();
        mvc.perform(post("/invoices/" + fixture.invoice.getId()).with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("invoiceNumber", "PERMITTED").param("invoiceDate", LocalDate.now().toString()).param("currencyCode", "RUB")
                .param("paymentSubmittedDate", LocalDate.now().toString())).andExpect(status().is3xxRedirection());
        mvc.perform(post("/projects/" + fixture.first.getId() + "/procurements/" + fixture.firstOrder.getId()
                + "/invoices/" + fixture.invoice.getId() + "/submit-payment").with(csrf()).with(user(AppPrincipal.from(fixture.lead)))
                .param("paymentSubmittedById", "0").param("paymentSubmittedByName", "Forged")).andExpect(status().is3xxRedirection());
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
                new AccountingService.Filter(f.first.getDesignation(), AccountingService.Category.valueOf(delivery), null, null, false, 1));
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
        second.setPaymentSubmittedDate(LocalDate.now());
        second = invoices.create(f.first.getId(), f.firstOrder.getId(), second, null);
        var line = new SupplierInvoiceLine();
        line.setProcurementLine(f.firstLine);
        line.setQuantity(BigDecimal.ONE);
        invoices.addLine(f.first.getId(), f.firstOrder.getId(), second.getId(), line);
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
        return procurements.addLine(project.getId(), order.getId(), line);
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
