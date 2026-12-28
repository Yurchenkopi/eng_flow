package ru.yurch.engflow.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import ru.yurch.engflow.TestContract;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.model.AppUser;
import ru.yurch.engflow.model.CatalogItem;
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
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;
import ru.yurch.engflow.security.CurrentUserService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:invoice_mail;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@WithMockUser(username = "test-admin", roles = "ADMIN")
class InvoicePaymentMailIntegrationTest {

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("engflow.storage.root", storage::toString);
    }

    @Autowired
    EntityManager em;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    JdbcTemplate db;
    @Autowired
    InvoicePaymentMailService mail;
    @Autowired
    CurrentUserService users;
    @Autowired
    SupplierInvoiceService invoices;
    @Autowired
    ProcurementService orders;
    @Autowired
    SupplierInvoiceLineRepository lines;
    @Autowired
    AccountingService accounting;
    @MockitoBean
    MailTransport transport;
    @MockitoBean
    MailAccountService accounts;

    private String suffix;
    private Bill bill;
    private final AtomicInteger sends = new AtomicInteger();

    private record Bill(long id, long project, long procurement, long item, String file, String number) {
    }

    @BeforeEach
    void setup() throws Exception {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        bill = bill("a");
        var settings = new MailAccountService.Settings(users.require().id(), "YANDEX", "Engineer", "sender@example.test", "login",
                "localhost", 465, "TLS", "localhost", 993, "TLS", true, "Sent");
        when(accounts.currentSettings()).thenReturn(Optional.of(settings));
        when(accounts.currentCredentials()).thenReturn(new MailAccountService.Credentials(settings, "fixture-only"));
        when(transport.prepare(any(), any(), any(), any(), any(), any())).thenCallRealMethod();
        when(transport.captureSentMarker(any())).thenReturn(new MailTransport.MarkerResult(
                new MailTransport.CopyMarker("Sent", 100, 1, "b".repeat(64)), null));
        doAnswer(call -> {
            sends.incrementAndGet();
            return new MailTransport.SmtpResult(MailTransport.SmtpStatus.SENT, null);
        }).when(transport).send(any(), any());
        doReturn(new MailTransport.CopyResult(MailTransport.CopyStatus.SAVED, null)).when(transport).saveCopy(any(), any(), any());
    }

    private Bill bill(String name) throws Exception {
        String key = suffix + name;
        Files.writeString(storage.resolve(key + ".pdf"), "test invoice " + key);
        return tx.execute(status -> {
            var p = new Project();
            p.setDesignation("ИТ-" + key);
            p.setName("Тест");
            em.persist(p);
            var supplier = new Organization();
            supplier.setName("Поставщик " + key);
            supplier.getRoles().add(OrganizationRole.SUPPLIER);
            em.persist(supplier);
            var catalog = new CatalogItem();
            catalog.setName("Штуцер " + key);
            catalog.setDesignation(key);
            catalog.setMeasurementUnit(em.createQuery("select m from MeasurementUnit m where name='шт.'", MeasurementUnit.class)
                    .getSingleResult());
            em.persist(catalog);
            var item = new ProjectItem();
            item.setProject(p);
            item.setCatalogItem(catalog);
            var allocation = new ProjectItemAllocation();
            allocation.setProjectItem(item);
            allocation.setQuantity(BigDecimal.TEN);
            item.getAllocations().add(allocation);
            em.persist(item);
            em.flush();
            var order = new Procurement();
            order.setProject(p);
            order.setSupplier(supplier);
            order.setSequenceNumber(1);
            order.assignContract(TestContract.active(em, p));
            em.persist(order);
            var pl = new ProcurementLine();
            pl.setProcurement(order);
            pl.setProjectItem(item);
            pl.setRequestedQuantity(BigDecimal.TEN);
            em.persist(pl);
            var invoice = new SupplierInvoice();
            invoice.setInvoiceDate(LocalDate.now());
            invoice.setInvoiceNumber(key);
            invoice.setSupplier(supplier);
            invoice.setFileOriginalName(key + ".pdf");
            invoice.setFileContentType("application/pdf");
            invoice.setFileStorageName(key + ".pdf");
            em.persist(invoice);
            var line = new SupplierInvoiceLine();
            line.setSupplierInvoice(invoice);
            line.setProcurementLine(pl);
            line.setQuantity(new BigDecimal("4"));
            em.persist(line);
            em.flush();
            return new Bill(invoice.getId(), p.getId(), order.getId(), item.getId(), key + ".pdf", key);
        });
    }

    private InvoicePaymentMailService.Snapshot preview(List<Long> ids, String body) {
        return mail.preview(ids, "one@example.test;two@example.test;one@example.test", "СЧЕТА", body, 0L);
    }

    @Test
    void previewSendsNothingAndSuccessfulBatchSharesImmutableHistoryAndQuantityStatuses() throws Exception {
        var another = bill("b");
        var draft = preview(List.of(another.id(), bill.id(), bill.id()), "Правка <оплата>");
        assertThat(draft.bills()).hasSize(2);
        assertThat(draft.recipients()).isEqualTo("one@example.test, two@example.test");
        assertThat(draft.html()).contains("&lt;оплата&gt;");
        assertThat(mail.history(bill.id())).isEmpty();
        assertThat(lines.orderedByProjectItem(bill.item())).isEqualByComparingTo("0");
        var sent = mail.send(draft.id(), false);
        assertThat(sent.smtpState()).isEqualTo("SENT");
        assertThat(sent.copyState()).isEqualTo("SAVED");
        assertThat(mail.send(draft.id(), true).id()).isEqualTo(draft.id());
        assertThat(sends.get()).isEqualTo(1);
        assertThat(lines.orderedByProjectItem(bill.item())).isEqualByComparingTo("4");
        assertThat(lines.orderedByProcurement(another.procurement())).isEqualByComparingTo("4");
        assertThat(invoices.find(bill.id()).getPaymentSubmittedById()).isEqualTo(users.require().id());
        assertThat(invoices.find(bill.id()).getPaidDate()).isNull();
        assertThat(accounting.load(new AccountingService.Filter(bill.number(), AccountingService.Category.DUE, null, null,
                false, 1, null, null)).rows()).extracting(AccountingService.Row::id).contains(bill.id());
        db.update("update supplier_invoices set invoice_number='Renamed' where id=?", bill.id());
        assertThat(mail.history(bill.id())).extracting(InvoicePaymentMailService.Snapshot::id).containsExactly(sent.id());
        assertThat(mail.history(another.id()).getFirst().bills()).isEqualTo(sent.bills());
        assertThat(mail.get(sent.id()).html()).isEqualTo(draft.html());
    }

    @Test
    void manualSubmissionAndPaymentSurviveConfirmedRepeat() {
        invoices.submitForPayment(bill.id());
        var firstDate = invoices.find(bill.id()).getPaymentSubmittedAt();
        invoices.confirmPayment(bill.id(), LocalDate.now());
        var draft = preview(List.of(bill.id()), "");
        assertThat(draft.plain()).isEmpty();
        assertThat(draft.repeat()).isTrue();
        assertThatThrownBy(() -> mail.send(draft.id(), false)).isInstanceOf(IllegalArgumentException.class);
        assertThat(sends.get()).isZero();
        mail.send(draft.id(), true);
        assertThat(invoices.find(bill.id()).getPaymentSubmittedAt()).isEqualTo(firstDate);
        assertThat(invoices.find(bill.id()).getPaidDate()).isEqualTo(LocalDate.now());
    }

    @Test
    void unknownAndRejectedSmtpNeverChangeStatusesOrResendOnRefresh() {
        for (var result : List.of(MailTransport.SmtpStatus.ERROR, MailTransport.SmtpStatus.UNKNOWN)) {
            doReturn(new MailTransport.SmtpResult(result, "fixture")).when(transport).send(any(), any());
            var draft = preview(List.of(bill.id()), "");
            assertThat(mail.send(draft.id(), false).smtpState()).isEqualTo(result.name());
            assertThat(mail.send(draft.id(), true).smtpState()).isEqualTo(result.name());
            assertThat(invoices.find(bill.id()).getPaymentSubmittedDate()).isNull();
        }
        var repeat = preview(List.of(bill.id()), "");
        assertThat(repeat.repeat()).isTrue();
        assertThatThrownBy(() -> mail.send(repeat.id(), false)).isInstanceOf(IllegalArgumentException.class);
        verify(transport, never()).saveCopy(any(), any(), any());
    }

    @Test
    void failedImapStillRegistersPaymentSubmissionAndRetryOnlySavesOriginalBytes() {
        var messages = new ArrayList<byte[]>();
        doAnswer(call -> {
            messages.add(call.<MailTransport.Prepared>getArgument(1).mime());
            return new MailTransport.CopyResult(messages.size() == 1 ? MailTransport.CopyStatus.ERROR : MailTransport.CopyStatus.SAVED,
                    messages.size() == 1 ? "fixture" : null);
        }).when(transport).saveCopy(any(), any(), any());
        var id = preview(List.of(bill.id()), "").id();
        var sent = mail.send(id, false);
        assertThat(sent.copyState()).isEqualTo("ERROR");
        Instant date = invoices.find(bill.id()).getPaymentSubmittedAt();
        assertThat(date).isNotNull();
        assertThat(mail.retryCopy(id).copyState()).isEqualTo("SAVED");
        assertThat(messages.get(1)).isEqualTo(messages.get(0));
        assertThat(sends.get()).isEqualTo(1);
        assertThat(invoices.find(bill.id()).getPaymentSubmittedAt()).isEqualTo(date);
    }

    @Test
    void changedOrMissingOriginalBlocksBeforeSmtp() throws Exception {
        var id = preview(List.of(bill.id()), "").id();
        var path = storage.resolve(bill.file());
        var bytes = Files.readAllBytes(path);
        bytes[0] ^= 1;
        Files.write(path, bytes);
        assertThatThrownBy(() -> mail.send(id, false)).isInstanceOf(IllegalStateException.class);
        Files.delete(path);
        assertThatThrownBy(() -> mail.send(id, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> preview(List.of(bill.id()), "")).isInstanceOf(IllegalArgumentException.class);
        assertThat(sends.get()).isZero();
        assertThat(mail.history(bill.id())).isEmpty();
    }

    @Test
    void simultaneousPostsAndDistinctDraftsCannotResendOrEditInFlightInvoice() throws Exception {
        var id = preview(List.of(bill.id()), "").id();
        var other = preview(List.of(bill.id()), "").id();
        var started = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        doAnswer(call -> {
            sends.incrementAndGet();
            started.countDown();
            assertThat(proceed.await(15, TimeUnit.SECONDS)).isTrue();
            return new MailTransport.SmtpResult(MailTransport.SmtpStatus.SENT, null);
        }).when(transport).send(any(), any());
        try (var pool = Executors.newSingleThreadExecutor()) {
            var future = pool.submit(() -> {
                signIn("test-admin");
                try {
                    return mail.send(id, false);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            try {
                assertThat(started.await(12, TimeUnit.SECONDS)).isTrue();
                assertThat(mail.send(id, false).smtpState()).isEqualTo("SENDING");
                assertThatThrownBy(() -> mail.send(other, false)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(() -> invoices.deleteFile(bill.id())).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(() -> orders.delete(bill.project(), bill.procurement())).isInstanceOf(IllegalStateException.class);
            } finally {
                proceed.countDown();
            }
            assertThat(future.get(15, TimeUnit.SECONDS).smtpState()).isEqualTo("SENT");
        }
        assertThatThrownBy(() -> mail.send(other, true)).isInstanceOf(IllegalArgumentException.class);
        assertThat(sends.get()).isEqualTo(1);
    }

    @Test
    void scopedLeadMustOwnAllProjectsIncludingFrozenHistoryAndOrdinaryUsersCannotSend() throws Exception {
        var another = bill("shared");
        var id = preview(List.of(bill.id(), another.id()), "").id();
        mail.send(id, false);
        String lead = account(UserRole.LEAD_ENGINEER, bill.project());
        signIn(lead);
        assertThat(mail.history(bill.id())).isEmpty();
        assertThatThrownBy(() -> mail.get(id)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> preview(List.of(bill.id(), another.id()), "")).isInstanceOf(AccessDeniedException.class);
        signIn(account(UserRole.ACCOUNTANT, null));
        assertThat(mail.history(bill.id())).hasSize(1);
        assertThatThrownBy(() -> mail.retryCopy(id)).isInstanceOf(AccessDeniedException.class);
        signIn(account(UserRole.USER, null));
        assertThatThrownBy(() -> mail.get(id)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> mail.send(id, true)).isInstanceOf(AccessDeniedException.class);
    }

    private String account(UserRole role, Long project) {
        return tx.execute(status -> {
            var user = new AppUser();
            user.setUsername((role.name() + suffix).toLowerCase(java.util.Locale.ROOT));
            user.setFullName("Fixture " + role);
            user.setPasswordHash("unused");
            user.setRoles(new java.util.HashSet<>(Set.of(role)));
            em.persist(user);
            em.flush();
            if (project != null) {
                db.update("insert into project_responsible_engineers(project_id,app_user_id) values(?,?)", project, user.getId());
            }
            return user.getUsername();
        });
    }

    private static void signIn(String username) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(username, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
