package ru.yurch.engflow.service;

import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.persistence.EntityManager;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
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
    InvoiceMailStore store;
    @Autowired
    InvoiceLetterComposer composer;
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
    @Autowired
    ContractDemandService demand;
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
        return bill(name, null);
    }

    private Bill bill(String name, Long sharedInvoice) throws Exception {
        String key = suffix + name;
        if (sharedInvoice == null) {
            Files.writeString(storage.resolve(key + ".pdf"), "test invoice " + key);
        }
        return tx.execute(status -> {
            var p = new Project();
            p.setDesignation("ИТ-" + key);
            p.setName("Тест");
            em.persist(p);
            var invoice = sharedInvoice == null ? new SupplierInvoice() : em.find(SupplierInvoice.class, sharedInvoice);
            var supplier = invoice.getSupplier();
            if (supplier == null) {
                supplier = new Organization();
                supplier.setName("Поставщик " + key);
                supplier.getRoles().add(OrganizationRole.SUPPLIER);
                em.persist(supplier);
            }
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
            order.setSequenceNumber(sharedInvoice == null ? 1 : 2);
            order.assignContract(TestContract.active(em, p));
            em.persist(order);
            var pl = new ProcurementLine();
            pl.setProcurement(order);
            pl.setProjectItem(item);
            pl.setRequestedQuantity(BigDecimal.TEN);
            em.persist(pl);
            if (sharedInvoice == null) {
                invoice.setInvoiceDate(LocalDate.now());
                invoice.setInvoiceNumber(key);
                invoice.setSupplier(supplier);
                invoice.setFileOriginalName(key + ".pdf");
                invoice.setFileContentType("application/pdf");
                invoice.setFileStorageName(key + ".pdf");
                em.persist(invoice);
            }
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
    void contractTableRendersExactlyThePreviewIntoBothMimeParts() throws Exception {
        // Add an allocation from another project and contract to the very same invoice.
        bill("second-project", bill.id());
        var ordinary = bill("ordinary");
        var selected = List.of(bill.id(), ordinary.id(), bill.id());
        var composition = composer.compose(selected);
        var draft = preview(selected, "Своя пометка <оплата>\n\n" + composition.body());
        assertThat(draft.bills()).hasSize(2);
        assertThat(draft.html()).containsOnlyOnce("<strong>" + bill.file() + "</strong>").containsOnlyOnce(ordinary.file())
                .containsOnlyOnce("Распределение позиций — ниже").contains("&lt;оплата&gt;", ">Проект</th>", ">Договор</th>");
        mail.send(draft.id(), false);
        var capture = ArgumentCaptor.forClass(MailTransport.Prepared.class);
        verify(transport).send(any(), capture.capture());
        var session = Session.getInstance(new Properties());
        var message = new MimeMessage(session, new ByteArrayInputStream(capture.getValue().mime()));
        var mixed = (Multipart) message.getContent();
        var alternatives = (Multipart) mixed.getBodyPart(0).getContent();
        assertThat(mixed.getCount()).isEqualTo(3);
        assertThat(List.of(mixed.getBodyPart(1).getFileName(), mixed.getBodyPart(2).getFileName()))
                .containsExactlyInAnyOrder(bill.file(), ordinary.file());
        assertThat(mail.history(ordinary.id()).getFirst().html()).isEqualTo(draft.html());
        assertThat(alternatives.getBodyPart(0).getContent().toString().replace("\r\n", "\n")).isEqualTo(draft.plain());
        assertThat(alternatives.getBodyPart(1).getContent().toString().replace("\r\n", "\n")).isEqualTo(draft.html());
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
    void cancelSharedInvoiceReopensBothProjectsAndAllowsAFreshCorrectedSend() throws Exception {
        var other = bill("second-project", bill.id());
        var first = mail.send(preview(List.of(bill.id()), "Первоначальная версия").id(), false);
        var previous = invoices.find(bill.id()).getPaymentSubmittedAt();
        var obsoleteDraft = preview(List.of(bill.id()), "Устаревший черновик");
        var due = new AccountingService.Filter(bill.number(), AccountingService.Category.DUE, null, null, false, 1, null, null);
        assertThat(accounting.load(due).rows()).extracting(AccountingService.Row::id).contains(bill.id());
        invoices.setPaymentSubmission(bill.id(), false, 0);
        var cancelled = invoices.paymentControl(bill.id());
        assertThat(cancelled.cancelledAt()).isNotNull();
        assertThat(cancelled.cancelledBy()).isEqualTo(users.require().fullName());
        assertThat(accounting.load(due).rows()).isEmpty();
        assertThat(invoices.find(bill.id()).getPaymentSubmittedByName()).isNull();
        for (Bill side : List.of(bill, other)) {
            assertInvoiceProgress(side, "0", "procurement-planned");
        }
        assertThatThrownBy(() -> mail.send(obsoleteDraft.id(), true)).hasMessageContaining("заново");
        var header = new SupplierInvoice();
        header.setInvoiceNumber("Исправленный");
        header.setInvoiceDate(LocalDate.now());
        header.setPaymentSubmittedDate(LocalDate.now()); // The header editor must not re-submit a cancelled invoice.
        invoices.update(bill.id(), header, null);
        assertThat(invoices.find(bill.id()).getPaymentSubmittedDate()).isNull();
        var fresh = preview(List.of(bill.id()), "Уточнённая версия");
        assertThatThrownBy(() -> mail.send(fresh.id(), false)).isInstanceOf(IllegalArgumentException.class);
        mail.send(fresh.id(), true);
        assertThat(invoices.find(bill.id()).getPaymentSubmittedAt()).isAfter(previous);
        assertThatThrownBy(() -> invoices.setPaymentSubmission(bill.id(), false, 0)).hasMessageContaining("изменился");
        assertThat(mail.history(bill.id())).extracting(InvoicePaymentMailService.Snapshot::id).containsExactly(fresh.id(), first.id());
        assertThat(mail.get(first.id()).plain()).isEqualTo("Первоначальная версия");
        for (Bill side : List.of(bill, other)) {
            assertInvoiceProgress(side, "4", "procurement-order");
        }
    }

    private void assertInvoiceProgress(Bill side, String quantity, String css) {
        assertThat(lines.orderedByProjectItem(side.item())).isEqualByComparingTo(quantity);
        assertThat(lines.orderedByProcurement(side.procurement())).isEqualByComparingTo(quantity);
        tx.executeWithoutResult(status -> {
            var progress = orders.progress(em.find(ProjectItem.class, side.item()));
            assertThat(progress.status().getCssClass()).isEqualTo(css);
            var projectDemand = demand.calculate(Set.of(em.find(Procurement.class, side.procurement()).getContractLine().getId()));
            var product = projectDemand.products().getFirst();
            assertThat(product.balance().ordered()).isEqualByComparingTo(quantity);
            assertThat(product.progress().status().getCssClass()).isEqualTo(css);
        });
    }

    @Test
    void copyRetryAndLateAcceptanceDoNotRestoreCancelledSubmission() {
        doReturn(new MailTransport.CopyResult(MailTransport.CopyStatus.ERROR, "fixture")).when(transport).saveCopy(any(), any(), any());
        var first = mail.send(preview(List.of(bill.id()), "").id(), false);
        var concurrent = preview(List.of(bill.id()), "").id();
        db.update("update invoice_mail_batches set smtp_state='SENDING',smtp_started_at=current_timestamp where id=?", concurrent);
        assertThatThrownBy(() -> invoices.setPaymentSubmission(bill.id(), false, 0)).hasMessageContaining("уже выполняется");
        db.update("update invoice_mail_batches set smtp_started_at=? where id=?", java.time.OffsetDateTime.now().minusHours(1), concurrent);
        assertThat(mail.get(concurrent).smtpState()).isEqualTo("UNKNOWN");
        invoices.setPaymentSubmission(bill.id(), false, 0);
        tx.executeWithoutResult(status -> store.finish(concurrent,
                new MailTransport.SmtpResult(MailTransport.SmtpStatus.SENT, null), true));
        assertThat(mail.get(concurrent).smtpState()).isEqualTo("SENT");
        doReturn(new MailTransport.CopyResult(MailTransport.CopyStatus.SAVED, null)).when(transport).saveCopy(any(), any(), any());
        assertThat(mail.retryCopy(first.id()).copyState()).isEqualTo("SAVED");
        assertThat(invoices.find(bill.id()).getPaymentSubmittedDate()).isNull();
        assertThat(sends.get()).isEqualTo(1);
    }

    @Test
    void cancellationRequiresAccessToAllProjectsAndBlocksPaidOrReceivedBills() throws Exception {
        var other = bill("protected", bill.id());
        invoices.setPaymentSubmission(bill.id(), true, 0);
        signIn(account(UserRole.LEAD_ENGINEER, bill.project()));
        assertThatThrownBy(() -> invoices.setPaymentSubmission(bill.id(), false, 0)).isInstanceOf(AccessDeniedException.class);
        signIn("test-admin");
        tx.executeWithoutResult(status -> {
            var line = invoices.lines(bill.id(), other.procurement()).getFirst();
            var delivery = new ru.yurch.engflow.model.SupplierDelivery();
            delivery.setProcurement(line.getProcurementLine().getProcurement());
            delivery.setReceivedDate(LocalDate.now());
            em.persist(delivery);
            var position = new ru.yurch.engflow.model.SupplierDeliveryLine();
            position.setDelivery(delivery);
            position.setProcurementLine(line.getProcurementLine());
            position.setSupplierInvoiceLine(line);
            position.setQuantity(BigDecimal.ONE);
            em.persist(position);
        });
        assertThatThrownBy(() -> invoices.setPaymentSubmission(bill.id(), false, 0)).hasMessageContaining("приходы");
        invoices.confirmPayment(bill.id(), LocalDate.now());
        assertThatThrownBy(() -> invoices.setPaymentSubmission(bill.id(), false, 0)).hasMessageContaining("оплачен");
        assertThat(invoices.paymentControl(bill.id()).revision()).isZero();
        assertThat(invoices.find(bill.id()).getPaymentSubmittedDate()).isNotNull();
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
