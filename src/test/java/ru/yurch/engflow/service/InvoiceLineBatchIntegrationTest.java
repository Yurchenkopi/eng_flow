package ru.yurch.engflow.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.TestContract;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.MeasurementUnit;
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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:invoice_batch;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@WithMockUser(username = "test-admin", roles = "ADMIN")
class InvoiceLineBatchIntegrationTest {

    @Autowired
    private EntityManager em;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private SupplierInvoiceService invoices;
    @Autowired
    private ProcurementService orders;
    @Autowired
    private JdbcTemplate db;
    @Autowired
    private WebApplicationContext context;

    private record Fixture(long project, long order, long one, long two, long source, long next, long existing, long other) {
    }

    private Fixture f;

    @BeforeEach
    void init() {
        f = tx.execute(status -> {
            String key = UUID.randomUUID().toString().substring(0, 8);
            var project = new Project();
            project.setName("Тест");
            project.setDesignation("ИТ-" + key);
            em.persist(project);
            var supplier = new Organization();
            supplier.setName("Поставщик " + key);
            supplier.getRoles().add(OrganizationRole.SUPPLIER);
            em.persist(supplier);
            var order = new Procurement();
            order.setProject(project);
            order.setSupplier(supplier);
            order.setSequenceNumber(1);
            order.assignContract(TestContract.active(em, project));
            em.persist(order);
            var a = source(order, key + "A");
            var b = source(order, key + "B");
            var first = invoice(supplier, key + "1");
            var second = invoice(supplier, key + "2");
            var existing = link(first, a, "4");
            var other = link(second, a, "3");
            return new Fixture(project.getId(), order.getId(), first.getId(), second.getId(), a.getId(), b.getId(), existing.getId(),
                    other.getId());
        });
    }

    private ProcurementLine source(Procurement order, String key) {
        var catalog = new CatalogItem();
        catalog.setName("Деталь " + key);
        catalog.setDesignation(key);
        catalog.setMeasurementUnit(em.createQuery("select m from MeasurementUnit m where name='шт.'", MeasurementUnit.class)
                .getSingleResult());
        em.persist(catalog);
        var item = new ProjectItem();
        item.setProject(order.getProject());
        item.setCatalogItem(catalog);
        var allocation = new ProjectItemAllocation();
        allocation.setProjectItem(item);
        allocation.setQuantity(BigDecimal.TEN);
        item.getAllocations().add(allocation);
        em.persist(item);
        var pl = new ProcurementLine();
        pl.setProcurement(order);
        pl.setProjectItem(item);
        pl.setRequestedQuantity(BigDecimal.TEN);
        em.persist(pl);
        return pl;
    }

    private SupplierInvoice invoice(Organization supplier, String number) {
        var invoice = new SupplierInvoice();
        invoice.setSupplier(supplier);
        invoice.setInvoiceDate(LocalDate.now());
        invoice.setInvoiceNumber(number);
        em.persist(invoice);
        return invoice;
    }

    private SupplierInvoiceLine link(SupplierInvoice invoice, ProcurementLine source, String qty) {
        var line = new SupplierInvoiceLine();
        line.setSupplierInvoice(invoice);
        line.setProcurementLine(source);
        line.setQuantity(new BigDecimal(qty));
        em.persist(line);
        return line;
    }

    private String revision(long invoice) {
        return InvoiceLineBatch.revision(invoices.find(invoice), f.order(), invoices.lines(invoice, f.order()));
    }

    private InvoiceLineBatch.Row row(Long id, long source, String qty, String price) {
        return new InvoiceLineBatch.Row(id, source, qty, price, "Примечание", null, null, null, false);
    }

    private InvoiceLineBatch.Row deleted(long id, long source) {
        return new InvoiceLineBatch.Row(id, source, null, null, null, null, null, null, true);
    }

    private void save(long invoice, String revision, InvoiceLineBatch.Row... rows) {
        invoices.saveLines(f.project(), f.order(), invoice, new InvoiceLineBatch.Form(revision, Arrays.asList(rows)));
    }

    @Test
    void partialQuantitiesAndUnknownPricesPersistAndExplicitDeletionIsScoped() {
        var external = tx.execute(status -> {
            var order = new Procurement();
            var own = em.find(Procurement.class, f.order());
            order.setProject(own.getProject());
            order.setSupplier(own.getSupplier());
            order.setSequenceNumber(2);
            order.assignContract(own.getContractLine());
            em.persist(order);
            var outside = source(order, "external-" + f.one());
            return link(em.find(SupplierInvoice.class, f.one()), outside, "2").getId();
        });
        var before = invoices.lines(f.one(), f.order());
        assertThat(invoices.maxInvoiceQuantities(f.order(), before).get(f.existing())).isEqualByComparingTo("7");
        save(f.one(), revision(f.one()), row(f.existing(), f.source(), "7", "12,50"),
                new InvoiceLineBatch.Row(null, f.next(), "10", "", "", "FIXED_DATE", null, "2027-01-15", false));
        var after = invoices.lines(f.one(), f.order());
        assertThat(after).hasSize(2);
        assertThat(after.get(0).getQuantity()).isEqualByComparingTo("7");
        assertThat(after.get(0).getUnitPrice()).isEqualByComparingTo("12.50");
        assertThat(after.get(1).getUnitPrice()).isNull();
        assertThat(after.get(1).getPlannedDeliveryDate()).isEqualTo(LocalDate.of(2027, 1, 15));
        save(f.one(), revision(f.one()), deleted(f.existing(), f.source()), row(after.get(1).getId(), f.next(), "5", "0"));
        assertThat(invoices.lines(f.one())).extracting(SupplierInvoiceLine::getId)
                .containsExactlyInAnyOrder(external, after.get(1).getId());
        assertThat(invoices.lines(f.two())).extracting(SupplierInvoiceLine::getId).containsExactly(f.other());
    }

    @Test
    void invalidRowReportsFieldsWithoutApplyingEarlierEdit() {
        var revision = revision(f.one());
        var bad = new InvoiceLineBatch.Row(null, f.next(), "2,5", "-1", "", "FIXED_DATE", null, "2026-02-31", false);
        var ex = catchThrowableOfType(InvoiceLineBatch.Invalid.class,
                () -> save(f.one(), revision, row(f.existing(), f.source(), "6", "11"), bad));
        assertThat(ex.problems()).allMatch(p -> p.index() == 1).extracting(InvoiceLineBatch.Problem::field)
                .contains("quantity", "unitPrice", "plannedDeliveryDate");
        assertThat(revision(f.one())).isEqualTo(revision);
        var forged = row(f.other(), f.source(), "1", null);
        assertThatThrownBy(() -> save(f.one(), revision, forged)).isInstanceOf(InvoiceLineBatch.Invalid.class);
        assertThatThrownBy(() -> save(f.one(), revision, row(null, f.next(), "1", null)))
                .isInstanceOf(InvoiceLineBatch.Invalid.class);
        assertThatThrownBy(() -> save(f.one(), revision, row(f.existing(), f.source(), "4", null), row(null, f.source(), "1", null)))
                .isInstanceOf(InvoiceLineBatch.Invalid.class);
        assertThat(revision(f.one())).isEqualTo(revision);
    }

    @Test
    void staleSameInvoiceAndNewAllocationOnAnotherInvoiceCannotOverwriteCurrentValues() {
        var stale = revision(f.one());
        save(f.one(), stale, row(f.existing(), f.source(), "5", "5"));
        assertThatThrownBy(() -> save(f.one(), stale, deleted(f.existing(), f.source()))).isInstanceOf(IllegalStateException.class);
        var refreshed = revision(f.one());
        save(f.two(), revision(f.two()), row(f.other(), f.source(), "5", null));
        assertThatThrownBy(() -> save(f.one(), refreshed, row(f.existing(), f.source(), "6", null)))
                .isInstanceOf(InvoiceLineBatch.Invalid.class);
        assertThat(invoices.lines(f.one()).getFirst().getQuantity()).isEqualByComparingTo("5");
    }

    @Test
    void twoInvoicesCannotConsumeTheSameRemainingQuantity() throws Exception {
        var first = revision(f.one());
        var second = revision(f.two());
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> compete(f.one(), f.existing(), "4", first, gate));
            var b = pool.submit(() -> compete(f.two(), f.other(), "3", second, gate));
            gate.countDown();
            assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        assertThat(db.queryForObject("select sum(quantity) from supplier_invoice_lines where procurement_line_id=?",
                BigDecimal.class, f.next()))
                .isEqualByComparingTo("8");
    }

    @Test
    void firstInvoiceAllocationHonorsAnInFlightChangeToProcurementQuantity() throws Exception {
        var before = revision(f.one());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var a = pool.submit(() -> {
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("test-admin", "test",
                        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
                try {
                    tx.executeWithoutResult(status -> {
                        orders.updateLineQuantity(f.project(), f.order(), f.next(), new BigDecimal("2"));
                        entered.countDown();
                        try {
                            if (!release.await(10, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("Нет второго участника");
                            }
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(ex);
                        }
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            try (var other = Executors.newSingleThreadExecutor()) {
                var ready = new CountDownLatch(1);
                var b = other.submit(() -> {
                    ready.countDown();
                    return compete(f.one(), f.existing(), "4", before, new CountDownLatch(0));
                });
                try {
                    assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThatThrownBy(() -> b.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
                } finally {
                    release.countDown();
                }
                a.get(10, TimeUnit.SECONDS);
                assertThat(b.get(10, TimeUnit.SECONDS)).isFalse();
            } finally {
                release.countDown();
            }
        }
        assertThat(invoices.lines(f.one(), f.order())).extracting(SupplierInvoiceLine::getId).containsExactly(f.existing());
    }

    private boolean compete(long invoice, long existing, String qty, String revision, CountDownLatch gate) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("test-admin", "test",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        try {
            gate.await(5, TimeUnit.SECONDS);
            save(invoice, revision, row(existing, f.source(), qty, null), row(null, f.next(), "8", null));
            return true;
        } catch (InvoiceLineBatch.Invalid ex) {
            assertThat(ex.problems()).extracting(InvoiceLineBatch.Problem::field).contains("quantity");
            return false;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void receivedQuantityIsAFloorAndPaidInvoicesCannotBeEdited() {
        tx.executeWithoutResult(status -> {
            var invoice = em.find(SupplierInvoice.class, f.one());
            invoice.setPaymentSubmittedDate(LocalDate.now());
            var d = new SupplierDelivery();
            d.setProcurement(em.find(Procurement.class, f.order()));
            d.setReceivedDate(LocalDate.now());
            var dl = new SupplierDeliveryLine();
            dl.setDelivery(d);
            dl.setProcurementLine(em.find(ProcurementLine.class, f.source()));
            dl.setSupplierInvoiceLine(em.find(SupplierInvoiceLine.class, f.existing()));
            dl.setQuantity(new BigDecimal("2"));
            d.getLines().add(dl);
            em.persist(d);
        });
        var before = revision(f.one());
        assertThatThrownBy(() -> save(f.one(), before, row(f.existing(), f.source(), "1", null)))
                .isInstanceOf(InvoiceLineBatch.Invalid.class);
        assertThatThrownBy(() -> save(f.one(), before, deleted(f.existing(), f.source()))).isInstanceOf(InvoiceLineBatch.Invalid.class);
        tx.executeWithoutResult(status -> em.find(SupplierInvoice.class, f.one()).confirmPayment(LocalDate.now(), 1L, "Бухгалтер"));
        assertThatThrownBy(() -> save(f.one(), revision(f.one()), row(f.existing(), f.source(), "3", null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("оплачен");
        assertThat(invoices.lines(f.one()).getFirst().getQuantity()).isEqualByComparingTo("4");
    }

    @Test
    void endpointEnforcesProjectRoleAndCsrfAndReturnsIndexedJsonErrors() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        var lead = "batch-lead-" + f.one();
        db.update("""
                insert into app_users(username,password_hash,full_name,enabled,security_version,created_at,updated_at)
                values (?,'test only',?,true,0,current_timestamp,current_timestamp)
                """, lead, lead);
        db.update("insert into app_user_roles(app_user_id,role) select id,'LEAD_ENGINEER' from app_users where username=?", lead);
        String url = "/projects/" + f.project() + "/procurements/" + f.order() + "/invoices/" + f.one() + "/lines/batch";
        String json = """
                {"revision":"%s","rows":[{"id":%d,"procurementLineId":%d,"quantity":"7","unitPrice":"bad"}]}
                """.formatted(revision(f.one()), f.existing(), f.source());
        mvc.perform(post(url).with(user(lead)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isForbidden());
        mvc.perform(post(url).with(user("test-admin")).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isForbidden());
        db.update("insert into project_responsible_engineers(project_id,app_user_id) select ?,id from app_users where username=?",
                f.project(), lead);
        mvc.perform(post(url).with(user(lead)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().is(422)).andExpect(jsonPath("$.errors[0].index").value(0))
                .andExpect(jsonPath("$.errors[0].field").value("unitPrice"));
        mvc.perform(post(url).with(user(lead)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json.replace("bad", "15")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.saved").value(true));
        mvc.perform(post(url).with(user(lead)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isConflict());
    }
}
