package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import jakarta.persistence.EntityManager;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.TestContract;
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
import ru.yurch.engflow.service.RfqService.Address;
import ru.yurch.engflow.service.RfqService.Command;
import ru.yurch.engflow.service.RfqService.Scope;
import ru.yurch.engflow.service.RfqService.Selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:rfq_workflow;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@Transactional
@WithMockUser(username = "test-admin", roles = "ADMIN")
class RfqWorkflowTest {

    @TempDir
    static Path storage;
    @Autowired
    EntityManager em;
    @Autowired
    RfqService rfq;
    @Autowired
    ProcurementService orders;
    @Autowired
    ContractDemandService demand;
    @Autowired
    ProcurementRequestState requestState;
    @Autowired
    JdbcTemplate db;
    @Autowired
    WebApplicationContext context;
    private Project project;
    private ProjectItem item;
    private CatalogItem product;
    private ContractLine line;
    private Scope scope;
    private MockMvc mvc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("engflow.storage.root", storage::toString);
    }

    private Project project(String designation) {
        var p = new Project();
        p.setDesignation(designation);
        p.setName("Установка");
        em.persist(p);
        return p;
    }

    private ProjectItem item(Project p, CatalogItem c) {
        var i = new ProjectItem();
        i.setProject(p);
        i.setCatalogItem(c);
        var a = new ProjectItemAllocation();
        a.setProjectItem(i);
        a.setQuantity(BigDecimal.TEN);
        i.getAllocations().add(a);
        em.persist(i);
        em.flush();
        return i;
    }

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .alwaysDo(result -> org.springframework.security.core.context.SecurityContextHolder.setContext(
                        org.springframework.security.test.context.TestSecurityContextHolder.getContext()))
                .build();
        project = project("ИНТ-ВНУТР");
        product = new CatalogItem();
        product.setDesignation("A-01");
        product.setName("Фитинг <М>");
        product.setMeasurementUnit(
                em.createQuery("select m from MeasurementUnit m where m.name='шт.'", MeasurementUnit.class).getSingleResult());
        em.persist(product);
        item = item(project, product);
        line = TestContract.active(em, project);
        scope = new Scope(project.getId(), null, null);
    }

    private String key() {
        return line.getId() + ":" + item.getId();
    }

    private Selection sel(String k, String quantity, boolean extra) {
        return new Selection(k, new BigDecimal(quantity), extra);
    }

    private Command command(Scope s, List<Selection> picks, String format, List<Address> entries, String pasted) {
        var t = rfq.templates().stream().filter(v -> v.preferredFormat().equals(format)).findFirst().orElseThrow();
        return new Command(s, picks, entries, pasted, t.id(), format, t.subject(), t.body());
    }

    private long persisted(Command command) {
        return rfq.prepare(command).id();
    }

    private long market(String quantity, boolean extra, String pasted) {
        return persisted(command(scope, List.of(sel(key(), quantity, extra)), "HTML", List.of(), pasted));
    }

    private void sendAll(long id) {
        rfq.register(id, rfq.draft(id).letters().stream().map(RfqService.Letter::id).toList());
    }

    private ContractDemandService.Balance balance() {
        return demand.calculate(Set.of(line.getId())).products().getFirst().balance();
    }

    private Procurement order(String requested) {
        var supplier = new Organization();
        supplier.setName("Организация " + requested);
        supplier.getRoles().add(OrganizationRole.SUPPLIER);
        em.persist(supplier);
        em.flush();
        var po = new Procurement();
        po.setSupplier(supplier);
        po.setContractLineId(line.getId());
        po = orders.create(project.getId(), po);
        var pl = new ProcurementLine();
        pl.setProjectItem(item);
        pl.setRequestedQuantity(new BigDecimal(requested));
        orders.addLine(project.getId(), po.getId(), pl, true);
        em.flush();
        return po;
    }

    @Test
    void procurementQuantitiesAndLegacySendAreNotCountedTwice() throws Exception {
        var po = order("3");
        var linked = new Scope(project.getId(), null, po.getId());
        assertThat(rfq.sources(linked, List.of()).getFirst().maximum()).isEqualByComparingTo("3");
        long id = persisted(command(linked, List.of(sel(key(), "2", false)), "HTML", List.of(), "a@test.ru"));
        sendAll(id);
        assertThat(balance().requested()).isEqualByComparingTo("2");
        assertThat(orders.status(po).name()).isEqualTo("PARTIALLY_REQUESTED");
        assertThat(rfq.history(linked)).hasSize(1);
        String legacy = "/projects/" + project.getId() + "/procurements/" + po.getId() + "/rfq-sent";
        mvc.perform(post(legacy).with(csrf())).andExpect(status().is3xxRedirection());
        assertThat(balance().requested()).isEqualByComparingTo("2");
        mvc.perform(post(legacy).with(csrf()).param("confirmed", "true")).andExpect(status().is3xxRedirection());
        em.flush();
        assertThat(balance().requested()).isEqualByComparingTo("3");
    }

    @Test
    void procurementEditInvalidatesObsoleteDraftButRegisteringDoesNotProtectTheLine() {
        var po = order("3");
        var linked = new Scope(project.getId(), null, po.getId());
        var old = persisted(command(linked, List.of(sel(key(), "3", false)), "HTML", List.of(), "a@test.ru"));
        var row = orders.lines(po.getId()).getFirst();
        var edit = new ProcurementLineBatch.Row(row.getId(), item.getId(), BigDecimal.ONE, "Изменено", false);
        orders.saveLines(project.getId(), po.getId(),
                new ProcurementLineBatch.Form(ProcurementLineBatch.revision(po, List.of(row)), List.of(edit)));
        assertThatThrownBy(() -> sendAll(old)).hasMessageContaining("изменились");
        var fresh = persisted(command(linked, List.of(sel(key(), "1", false)), "HTML", List.of(), "a@test.ru"));
        sendAll(fresh);
        var revision = ProcurementLineBatch.revision(po, orders.lines(po.getId()));
        assertThat(orders.protectedLineIds(po.getId())).doesNotContain(row.getId());
        orders.saveLines(project.getId(), po.getId(), new ProcurementLineBatch.Form(revision, List.of(edit)));
    }

    @Test
    void editsAndAdditionalRequestsOnlyCoverCurrentQuantitiesOnce() {
        var po = order("3");
        var linked = new Scope(project.getId(), null, po.getId());
        var row = orders.lines(po.getId()).getFirst();
        assertThat(requestState.summary(po.getId()).info()).isEqualTo("Запрос ещё не отправлен");
        long sent = persisted(command(linked, List.of(sel(key(), "2", false)), "HTML", List.of(), "a@test.ru,b@test.ru"));
        sendAll(sent);
        assertThat(requestState.summary(po.getId()).info()).contains("часть", "вручную");
        orders.updateLineQuantity(project.getId(), po.getId(), row.getId(), new BigDecimal("5"));
        em.flush();
        var source = rfq.sources(linked, List.of()).getFirst();
        assertThat(source.suggested(true)).isEqualByComparingTo("3");
        var extra = persisted(command(linked, List.of(sel(key(), "3", true)), "HTML", List.of(), "c@test.ru"));
        sendAll(extra);
        assertThat(requestState.summary(po.getId()).full()).isTrue();
        orders.updateLineQuantity(project.getId(), po.getId(), row.getId(), BigDecimal.ONE);
        em.flush();
        orders.updateLineQuantity(project.getId(), po.getId(), row.getId(), new BigDecimal("3"));
        em.flush();
        assertThat(balance().requested()).isEqualByComparingTo("1");
        assertThat(rfq.draft(sent).lines().getFirst().quantity()).isEqualByComparingTo("2");
        orders.cancelRfqSent(project.getId(), po.getId());
        assertThat(requestState.summary(po.getId()).info()).contains("Отметка отменена");
        assertThat(balance().requested()).isZero();
        assertThat(rfq.draft(sent).letters()).allMatch(RfqService.Letter::sent);
        assertThat(rfq.draft(extra).lines().getFirst().quantity()).isEqualByComparingTo("3");
    }

    @Test
    void procurementResetNeverClearsMonitoringOrAnotherPurchasesCoverage() {
        var po = order("3");
        var other = order("4");
        sendAll(market("6", false, "monitor@test.ru"));
        orders.markRfqSent(project.getId(), po.getId());
        orders.markRfqSent(project.getId(), other.getId());
        assertThat(balance().requested()).isEqualByComparingTo("7");
        orders.cancelRfqSent(project.getId(), po.getId());
        assertThat(balance().requested()).isEqualByComparingTo("6");
        assertThat(rfq.sources(new Scope(project.getId(), null, other.getId()), List.of()).getFirst().covered())
                .isEqualByComparingTo("4");
        assertThat(rfq.sources(new Scope(project.getId(), null, po.getId()), List.of()).getFirst().covered()).isZero();
    }

    @Test
    void deletingAndReaddingSameItemCannotInheritCoverageOrOldDraft() {
        var po = order("3");
        var linked = new Scope(project.getId(), null, po.getId());
        long old = persisted(command(linked, List.of(sel(key(), "2", false)), "HTML", List.of(), "a@test.ru"));
        orders.markRfqSent(project.getId(), po.getId());
        orders.deleteLine(project.getId(), po.getId(), orders.lines(po.getId()).getFirst().getId());
        em.flush();
        var row = new ProcurementLine();
        row.setProjectItem(item);
        row.setRequestedQuantity(new BigDecimal("3"));
        orders.addLine(project.getId(), po.getId(), row, true);
        em.flush();
        assertThat(requestState.summary(po.getId()).any()).isFalse();
        assertThatThrownBy(() -> sendAll(old)).hasMessageContaining("изменились");
    }

    @Test
    void independentMonitoringFiveIndividualRecipientsOneCoverageAndFullPurchase() {
        long id = market("10", false, "a@x.ru,b@x.ru;c@x.ru\nd@x.ru\ne@x.ru");
        assertThat(balance().requested()).isZero();
        var draft = rfq.draft(id);
        assertThat(draft.letters()).hasSize(5);
        assertThat(draft.letters().getFirst().plainBody()).startsWith("Добрый день!").doesNotContain("b@x.ru", "ИНТ-ВНУТР");
        rfq.register(id, List.of(draft.letters().getFirst().id()));
        assertThat(balance().requested()).isEqualByComparingTo("10");
        assertThat(rfq.draft(id).letters().stream().filter(RfqService.Letter::sent)).hasSize(1);
        sendAll(id);
        sendAll(id);
        assertThat(balance().requested()).isEqualByComparingTo("10");
        assertThat(balance().unplanned()).isEqualByComparingTo("10");
        assertThat(orders.remaining(item, line)).isEqualByComparingTo("10");
        assertThat(order("10").getId()).isPositive();
        assertThat(balance().requested()).isEqualByComparingTo("10");
    }

    @Test
    void repeatAdditionalAndCompetingDraftsUseIdentifiedDemand() {
        sendAll(market("3", false, "a@x.ru"));
        sendAll(market("3", false, "b@x.ru"));
        assertThat(balance().requested()).isEqualByComparingTo("3");
        long first = market("2", true, "c@x.ru");
        long competing = market("2", true, "d@x.ru");
        sendAll(first);
        assertThat(balance().requested()).isEqualByComparingTo("5");
        assertThatThrownBy(() -> sendAll(competing)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bareEmailContactDedupeAndEscapedTemplatesWithoutDirectoryWrites() {
        var org = line.getContract().getCustomer();
        db.update("insert into contacts(organization_id,full_name,email,is_primary) values (?,?,?,false)",
                org.getId(), "Александр", "name@x.ru");
        long contact = db.queryForObject("select id from contacts where email='name@x.ru'", Long.class);
        long number = db.queryForObject("select count(*) from organizations", Long.class);
        rfq.saveSignature(null, "Основная", "С уважением, <инженер>", true);
        var c = command(scope, List.of(sel(key(), "3", false)), "HTML", List.of(new Address(null, null, contact)),
                " NAME@X.RU ;other@x.ru");
        long id = persisted(c);
        var messages = rfq.draft(id).letters();
        assertThat(messages).hasSize(2);
        assertThat(messages.getFirst().htmlBody()).contains("Добрый день, Александр!", "&lt;М&gt;", "&lt;инженер&gt;", "<table");
        assertThat(messages.getLast().plainBody()).startsWith("Добрый день!");
        assertThat(messages.getFirst().htmlBody().split("<th style=")).hasSize(5);
        assertThat(db.queryForObject("select count(*) from organizations", Long.class)).isEqualTo(number);
        assertThatThrownBy(() -> RfqDocuments.recipients(List.of(), "bad")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RfqDocuments.validate("Тема", "{{unknown}}")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void severalContractsAndSeveralProjectsKeepDistributionAndOneExternalLine() {
        var anotherProject = project("ВНУТР-2");
        var otherItem = item(anotherProject, product);
        var second = new ContractLine(line.getContract(), anotherProject, 2, LocalDate.now().plusDays(2));
        second.activate();
        em.persist(second);
        var contract = new Contract("Ещё один", LocalDate.now(), line.getContract().getCustomer(), null,
                db.queryForObject("select min(id) from app_users", Long.class));
        em.persist(contract);
        var third = new ContractLine(contract, project, 2, LocalDate.now().plusDays(5));
        third.activate();
        em.persist(third);
        em.flush();
        long one = persisted(command(scope, List.of(sel(key(), "2", false), sel(third.getId() + ":" + item.getId(), "4", false)),
                "HTML", List.of(), "a@x.ru"));
        assertThat(rfq.draft(one).lines()).hasSize(2);
        assertThat(rfq.draft(one).external().getFirst().quantity()).isEqualByComparingTo("6");
        long many = persisted(command(new Scope(null, line.getContract().getId(), null),
                List.of(sel(key(), "1", false), sel(second.getId() + ":" + otherItem.getId(), "5", false)), "HTML", List.of(), "a@x.ru"));
        assertThat(rfq.draft(many).external()).hasSize(1);
        assertThat(rfq.draft(many).lines().stream().map(RfqService.Line::projectId).distinct()).hasSize(2);
        assertThat(rfq.history(new Scope(anotherProject.getId(), null, null))).hasSize(1);
    }

    @Test
    void historicalExcelAndEditedLettersAreFrozenAndShared() throws Exception {
        product.setMeasurementUnit(
                em.createQuery("select m from MeasurementUnit m where m.name='кг'", MeasurementUnit.class).getSingleResult());
        em.flush();
        var command = command(scope, List.of(sel(key(), "2.5", false)), "XLSX", List.of(), "a@x.ru;b@x.ru");
        long id = persisted(command);
        var before = rfq.download(id);
        byte[] source = before.resource().getContentAsByteArray();
        try (var wb = new XSSFWorkbook(before.resource().getInputStream())) {
            var sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getPhysicalNumberOfCells()).isEqualTo(4);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("№");
            assertThat(sheet.getRow(1).getCell(0).getNumericCellValue()).isEqualTo(1);
            var cell = sheet.getRow(1).getCell(3);
            assertThat(cell.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(cell.getNumericCellValue()).isEqualTo(2.5);
            assertThat(cell.getCellStyle().getDataFormatString()).contains("кг");
        }
        var original = rfq.draft(id);
        rfq.revise(id, original.letters().getFirst().id(), "Точная тема", "{{greeting}} Первый получатель");
        assertThat(rfq.draft(id).letters().getLast().subject()).isEqualTo(command.subject());
        sendAll(id);
        long other = persisted(command);
        assertThat(rfq.download(other).name()).isNotEqualTo(before.name()).endsWith("_1.xlsx");
        product.setName("Изменённый каталог");
        em.flush();
        rfq.saveTemplate(command.templateId(), "Обновлённый", "Запрос", "Другая тема", "Новый текст", "XLSX", false);
        assertThat(rfq.draft(id).external().getFirst().name()).isEqualTo("Фитинг <М>");
        assertThat(rfq.download(id).resource().getContentAsByteArray()).isEqualTo(source);
        assertThat(rfq.draft(id).letters().getFirst().subject()).isEqualTo("Точная тема");
        assertThatThrownBy(() -> rfq.revise(id, original.letters().getFirst().id(), "Иная", "Иное"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Autowired
    MeasurementUnitService unitSettings;

    @Test
    void requestUsesConfiguredIncrementAndItsSnapshotParticipatesInChangeValidation() {
        var unit = unitSettings.save(null, "набор", "Набор материалов", new BigDecimal("0.25"), true);
        product.setMeasurementUnit(unit);
        em.flush();
        assertThat(rfq.sources(scope, List.of(key())).getFirst().step()).isEqualByComparingTo("0.25");
        long id = market("0.75", false, "qty@example.test");
        assertThat(rfq.draft(id).lines().getFirst().quantity()).isEqualByComparingTo("0.75");
        assertThatThrownBy(() -> market("0.1", false, "qty@example.test")).isInstanceOf(IllegalArgumentException.class);
        // Even if the source item is later reassigned, the snapshot retains the
        // original unit.
        product.setMeasurementUnit(em.createQuery("select u from MeasurementUnit u where u.name='шт.'", MeasurementUnit.class)
                .getSingleResult());
        em.flush();
        assertThatThrownBy(() -> unitSettings.save(unit.getId(), unit.getName(), unit.getFullName(), BigDecimal.ONE, true))
                .hasMessageContaining("несовместим");
    }

    @Test
    void filteredAllocationsPrefillSelectedNeedAndRejectInvalidQuantities() {
        var first = item.getAllocations().getFirst();
        first.setQuantity(new BigDecimal("4"));
        var another = new ProjectItemAllocation();
        another.setProjectItem(item);
        another.setAppliesFor("Другой узел");
        another.setQuantity(new BigDecimal("6"));
        item.getAllocations().add(another);
        em.persist(another);
        em.flush();
        String selected = key() + ":" + first.getId();
        var rows = rfq.sources(scope, List.of(selected));
        assertThat(rows.getFirst().selectedQuantity()).isEqualByComparingTo("4");
        assertThat(rows.getFirst().maximum()).isEqualByComparingTo("10");
        assertThatThrownBy(() -> rfq.sources(scope, List.of(key() + ":999999"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> market("1.5", false, "qty@x.ru")).isInstanceOf(IllegalArgumentException.class);
        long id = persisted(command(scope, List.of(sel(selected, "5", false)), "HTML", List.of(), "qty@x.ru"));
        assertThat(rfq.draft(id).lines().getFirst().quantity()).isEqualByComparingTo("5");
    }

    @Test
    void singleInstallationRequestDoesNotTouchContractAndRequiresNoProcurement() {
        long id = persisted(command(scope, List.of(sel("0:" + item.getId(), "4", false)), "HTML", List.of(), "x@z.ru"));
        sendAll(id);
        assertThat(balance().requested()).isZero();
        assertThat(rfq.draft(id).head().procurementId()).isNull();
        assertThat(db.queryForObject("select count(*) from procurements where project_id=?", Long.class, project.getId())).isZero();
    }

    @Test
    void entryPointsRenderPreviewIsNotSendAndRegistrationRequiresCsrf() throws Exception {
        var path = "/supplier-requests";
        mvc.perform(get(path + "/compose").param("projectId", project.getId().toString()).param("key", key())).andExpect(status().isOk());
        var result = mvc.perform(post(path + "/prepare").with(csrf()).param("projectId", project.getId().toString()).param("key", key())
                .param("quantity", "3").param("pasted", "a@x.ru;b@x.ru")
                .param("templateId", String.valueOf(rfq.templates().getFirst().id()))
                .param("format", "HTML").param("subject", "Тема").param("body", "{{greeting}}\n{{items}}"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        assertThat(result).startsWith(path + "/");
        mvc.perform(get(result)).andExpect(status().isOk());
        mvc.perform(get(path + "/history").param("projectId", project.getId().toString())).andExpect(status().isOk());
        mvc.perform(get("/admin/rfq-templates")).andExpect(status().isOk());
        mvc.perform(get("/account/rfq-signature")).andExpect(status().isOk());
        assertThat(balance().requested()).isZero();
        mvc.perform(post(result + "/register")).andExpect(status().isForbidden());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder form() {
        return form("HTML");
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder form(String format) {
        return post("/supplier-requests/prepare").with(csrf())
                .param("projectId", project.getId().toString()).param("key", key()).param("quantity", "3")
                .param("templateId", String.valueOf(rfq.templates().getFirst().id())).param("format", format)
                .param("subject", "Запрос {{projectDesignation}}")
                .param("body", "{{greeting}}\n{{supplierName}}\n{{items}}\n{{signature}}");
    }

    @Test
    void neutralPreviewHasNoRegistrationTargetAndDoesNotPersistEvenForExcel() throws Exception {
        for (String format : List.of("HTML", "XLSX")) {
            var form = form(format);
            var result = mvc.perform(form.param("email", "").param("contactName", ""))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(result).contains("Предпросмотр без получателя", "Добрый день!", "<table style=", "Фитинг &lt;М&gt;", "3 шт.",
                    "Запрос ИНТ-ВНУТР", "data-copy").doesNotContain("rfq-register", "{{items}}", "&lt;table");
        }
        for (var table : List.of("supplier_requests", "supplier_request_letters", "supplier_request_lines")) {
            assertThat(db.queryForObject("select count(*) from " + table, Long.class)).isZero();
        }
        assertThat(balance().requested()).isZero();
    }

    @Test
    void invalidInputShowsValidationPageNotSecondaryNavigationFailure() throws Exception {
        var result = mvc.perform(form().param("pasted", "bad")).andExpect(status().isBadRequest()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(result).contains("Проверьте электронный адрес", "Вернуться к форме", "Test administrator");
    }

    @Test
    void purchaseAndConfigurationProduceActualIndividualDocuments() throws Exception {
        rfq.saveSignature(null, "Основная", "Автор <ИТ>", true);
        var po = order("3");
        var first = mvc.perform(form().param("procurementId", po.getId().toString()).param("email", "a@example.org")
                .param("contactName", "Анна, отдел снабжения")).andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        var html = mvc.perform(get(first)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("Добрый день, Анна, отдел снабжения!", "<table style=", "Автор &lt;ИТ&gt;", "3 шт.", "Организация 3",
                "Приветствие для получателя: Добрый день, Анна, отдел снабжения!", "Организация получателя: Организация 3")
                .doesNotContain("data-letter-select", "&lt;table");
        var multi = mvc.perform(form().param("email", "anna@example.org", "ivan@example.org").param("contactName", "Анна", "Иван"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        var rendered = mvc.perform(get(multi)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(rendered).contains("data-letter-select", "anna@example.org", "ivan@example.org", "Добрый день, Анна!",
                "Добрый день, Иван!");
        assertThat(balance().requested()).isZero();
    }

    @Test
    void supportedVariablesAreRenderedOnceAndQuantitiesDoNotLosePrecision() {
        var ctx = new RfqDocuments.Context("П-01", "Д-07", "Автор", "<Подпись>", LocalDate.of(2026, 12, 27));
        var recipient = new RfqDocuments.Recipient("a@example.org", "Анна", null, null, "ООО А&Б");
        var rows = List.of(new RfqDocuments.Row(1, "К-01", "Шайба", "шт.", new BigDecimal("38.0000")),
                new RfqDocuments.Row(2, "Л-01", "Лента", "м", new BigDecimal("2.5000")),
                new RfqDocuments.Row(3, "", "Расходник", "л", new BigDecimal("0.0001")));
        var letter = RfqDocuments.render("{{projectDesignation}} {{contractNumber}}", "<текст> " +
                String.join(" ", RfqDocuments.VARIABLES.stream().map(v -> "{{" + v + "}}").toList()), "HTML", recipient, ctx, rows);
        assertThat(letter.subject()).isEqualTo("П-01 Д-07");
        assertThat(letter.html()).contains("&lt;текст&gt;", "Добрый день, Анна!", "ООО А&amp;Б", "П-01", "Д-07", "Автор",
                "&lt;Подпись&gt;", "27.12.2026", "<table style=", "38 шт.", "2,5 м", "0,0001 л")
                .doesNotContain("{{", "38.0000", "&lt;table");
        assertThat(letter.plain()).doesNotContain("<table");
    }

    private void actor(String name, String role) {
        db.update("""
                insert into app_users(username,password_hash,full_name,enabled,security_version,created_at,updated_at)
                values (?,'unused',?,true,0,current_timestamp,current_timestamp)
                """, name, name);
        db.update("insert into app_user_roles(app_user_id,role) select id,? from app_users where username=?", role, name);
    }

    @Test
    void permissionsUseActualProjectsAndDoNotLeakSharedDraft() throws Exception {
        actor("lead-rfq", "LEAD_ENGINEER");
        actor("book-rfq", "ACCOUNTANT");
        actor("read-rfq", "USER");
        long id = market("4", false, "a@x.ru");
        for (String name : List.of("lead-rfq", "book-rfq", "read-rfq")) {
            mvc.perform(get("/supplier-requests/" + id).with(user(name))).andExpect(status().isForbidden());
            mvc.perform(post("/supplier-requests/" + id + "/register").with(user(name)).with(csrf()).param("letters", "1"))
                    .andExpect(status().isForbidden());
        }
        db.update("insert into project_responsible_engineers(project_id,app_user_id) select ?,id from app_users where username=?",
                project.getId(), "lead-rfq");
        mvc.perform(get("/supplier-requests/" + id).with(user("lead-rfq"))).andExpect(status().isOk());
        mvc.perform(get("/admin/rfq-templates").with(user("lead-rfq"))).andExpect(status().isForbidden());
        var otherProject = project("недоступный");
        var extra = item(otherProject, product);
        var other = new ContractLine(line.getContract(), otherProject, 1, LocalDate.now().plusDays(1));
        other.activate();
        em.persist(other);
        em.flush();
        long shared = persisted(command(new Scope(null, line.getContract().getId(), null),
                List.of(sel(key(), "1", false), sel(other.getId() + ":" + extra.getId(), "1", false)), "HTML", List.of(), "a@x.ru"));
        mvc.perform(get("/supplier-requests/" + shared).with(user("lead-rfq"))).andExpect(status().isForbidden());
        var history = mvc.perform(get("/supplier-requests/history").param("projectId", project.getId().toString()).with(user("lead-rfq")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(history).doesNotContain("href=\"/supplier-requests/" + shared + "\"");
    }

    @Test
    void personalSignaturesDefaultSelectionNoSignatureAndHistoricalSnapshots() throws Exception {
        long primary = rfq.saveSignature(null, "Основная", "Первый автор", true);
        long english = rfq.saveSignature(null, "Английская", "Regards,\nEngineer <test>", false);
        assertThat(rfq.signatures()).hasSize(2);
        assertThat(rfq.signature()).isEqualTo("Первый автор");
        rfq.defaultSignature(english);
        assertThat(rfq.signature()).isEqualTo("Regards,\nEngineer <test>");
        assertThat(rfq.signatures().stream().filter(RfqService.Signature::preferred)).hasSize(1);
        String selectedPreview = mvc.perform(form().param("signatureId", String.valueOf(primary)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(selectedPreview).contains("Первый автор").doesNotContain("Regards,");
        String defaultPreview = mvc.perform(form()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(defaultPreview).contains("Regards,<br>Engineer &lt;test&gt;", "Добрый день!");
        String emptyPreview = mvc.perform(form().param("signatureId", "0")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(emptyPreview).doesNotContain("Первый автор", "Regards,");
        var location = mvc.perform(form().param("signatureId", String.valueOf(english)).param("email", "a@x.ru", "b@x.ru")
                .param("contactName", "Анна", "Борис")).andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        long id = Long.parseLong(location.substring(location.lastIndexOf('/') + 1));
        sendAll(id);
        var stored = rfq.draft(id);
        rfq.saveSignature(english, "English", "Updated", false);
        rfq.deleteSignature(english);
        assertThat(rfq.draft(id).letters()).isEqualTo(stored.letters());
        assertThat(rfq.draft(id).head().signature()).isEqualTo("Regards,\nEngineer <test>");
        assertThat(rfq.signature()).isEmpty();
    }

    @Test
    void signatureOwnershipAndCsrfApplyToEveryAccountIncludingAdministrator() throws Exception {
        long own = rfq.saveSignature(null, "Администратор", "Персональный текст", true);
        actor("account-rfq", "USER");
        mvc.perform(get("/account/rfq-signature").with(user("account-rfq"))).andExpect(status().isOk());
        mvc.perform(post("/account/rfq-signature").with(user("account-rfq")).with(csrf())
                .param("name", "Личная").param("body", "Другой пользователь").param("preferred", "true"))
                .andExpect(status().is3xxRedirection());
        long other = db.queryForObject("select id from rfq_signatures where body='Другой пользователь'", Long.class);
        assertThat(other).isNotEqualTo(own);
        for (String action : List.of("save", "delete", "default")) {
            mvc.perform(post("/account/rfq-signature").with(user("account-rfq")).with(csrf()).param("action", action)
                    .param("id", String.valueOf(own)).param("name", "Попытка").param("body", "Попытка"))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/account/rfq-signature").with(csrf()).param("action", action)
                    .param("id", String.valueOf(other)).param("name", "Попытка").param("body", "Попытка"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(post("/account/rfq-signature").param("id", String.valueOf(own)).param("action", "delete"))
                .andExpect(status().isForbidden());
        assertThat(rfq.signatures()).extracting(RfqService.Signature::id).containsExactly(own);
        assertThat(rfq.signature()).isEqualTo("Персональный текст");
    }

    @Test
    void universalTemplateCategoryIsolatedAcrossEditorPreviewAndSaves() throws Exception {
        String path = "/admin/rfq-templates";
        mvc.perform(get(path).param("category", "UNIVERSAL")).andExpect(status().isOk());
        var supplier = rfq.templates().getFirst();
        assertThat(rfq.universalTemplates()).isEmpty();
        mvc.perform(post(path).with(csrf()).param("category", "UNIVERSAL").param("action", "save")
                .param("name", "Поздравление").param("purpose", "Универсальное письмо")
                .param("subject", "Новый год").param("body", "**{{greeting}}**").param("preferred", "true"))
                .andExpect(status().is3xxRedirection());
        var template = rfq.universalTemplates().getFirst();
        assertThat(template.name()).isEqualTo("Поздравление");
        assertThat(template.preferred()).isTrue();
        String editor = mvc.perform(get(path).param("category", "UNIVERSAL").param("id", String.valueOf(template.id())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(editor).contains("Поздравление", "Универсальные письма").doesNotContain("data-var=\"items\"", "Excel-вложение");
        String preview = mvc.perform(post(path).with(csrf()).param("category", "UNIVERSAL").param("action", "preview")
                .param("name", "Поздравление").param("subject", "Праздник").param("body", "**{{greeting}}**"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(preview).contains("<strong>Добрый день, Александр!</strong>").doesNotContain("<table");
        assertThat(rfq.templates()).noneMatch(t -> t.id() == template.id());
        mvc.perform(post(path).with(csrf()).param("category", "UNIVERSAL").param("id", String.valueOf(supplier.id()))
                .param("action", "delete")).andExpect(status().isBadRequest());
        mvc.perform(post(path).with(csrf()).param("id", String.valueOf(template.id())).param("name", "Нельзя")
                .param("subject", "Тема").param("body", "Текст").param("purpose", "Запрос"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(path).with(csrf()).param("category", "UNIVERSAL").param("id", String.valueOf(template.id()))
                .param("action", "delete")).andExpect(status().is3xxRedirection());
        assertThat(rfq.universalTemplates()).isEmpty();
        assertThat(rfq.templates().getFirst()).isEqualTo(supplier);
    }

    @Test
    void archivedTemplateNoLongerSelectableButItsSentLettersRemainFrozen() throws Exception {
        long templateId = rfq.saveTemplate(null, "Новый", "Запрос", "Тема", "{{greeting}}\n{{items}}",
                "HTML", true);
        assertThat(rfq.templates().getFirst().id()).isEqualTo(templateId);
        long requestId = persisted(new Command(scope, List.of(sel(key(), "2", false)), List.of(), "a@x.ru",
                templateId, "HTML", "Тема", "{{items}}"));
        sendAll(requestId);
        var before = rfq.draft(requestId).letters();
        mvc.perform(post("/admin/rfq-templates").with(csrf()).param("id", String.valueOf(templateId)).param("action", "delete"))
                .andExpect(status().is3xxRedirection());
        assertThat(rfq.templates()).noneMatch(t -> t.id() == templateId);
        assertThat(rfq.templates().getFirst().preferred()).isTrue();
        assertThat(rfq.draft(requestId).letters()).isEqualTo(before);
        assertThatThrownBy(() -> rfq.prepare(new Command(scope, List.of(sel(key(), "2", false)), List.of(), "a@x.ru",
                templateId, "HTML", "Тема", "{{items}}"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void legacyRequestsRetainUnnumberedSentLettersAndReviseReadyLettersInLegacyFormat() {
        long id = market("4", false, "a@x.ru;b@x.ru");
        db.update("update supplier_requests set numbered=false where id=?", id);
        var old = rfq.draft(id);
        var context = new RfqDocuments.Context("ИНТ-ВНУТР", "", old.head().authorName(), old.head().signature(),
                old.head().createdAt().toLocalDate());
        for (var m : old.letters()) {
            var rendered = RfqDocuments.render(m.subjectSource(), m.bodySource(), "HTML", "", "", context, old.external(), false);
            db.update("update supplier_request_letters set html_body=?,plain_body=? where id=?", rendered.html(), rendered.plain(), m.id());
        }
        rfq.register(id, List.of(old.letters().getFirst().id()));
        var sent = rfq.draft(id).letters().getFirst();
        assertThat(sent.plainBody()).doesNotContain("№");
        rfq.revise(id, old.letters().getLast().id(), "Уточнение", "{{items}}");
        assertThat(rfq.draft(id).letters().getLast().plainBody()).startsWith("Обозначение").doesNotContain("№");
        assertThat(rfq.draft(id).letters().getFirst()).isEqualTo(sent);
    }

}
