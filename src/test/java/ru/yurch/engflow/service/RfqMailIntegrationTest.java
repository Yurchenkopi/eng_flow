package ru.yurch.engflow.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.TestContract;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailAccountService.Credentials;
import ru.yurch.engflow.mail.MailAccountService.Settings;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.mail.MailTransport.CopyResult;
import ru.yurch.engflow.mail.MailTransport.CopyStatus;
import ru.yurch.engflow.mail.MailTransport.Envelope;
import ru.yurch.engflow.mail.MailTransport.Prepared;
import ru.yurch.engflow.mail.MailTransport.SmtpResult;
import ru.yurch.engflow.mail.MailTransport.SmtpStatus;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.MeasurementUnit;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.security.CurrentUserService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:rfq_mail;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@WithMockUser(username = "test-admin", roles = "ADMIN")
class RfqMailIntegrationTest {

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
    RfqService rfq;
    @Autowired
    RfqMailService delivery;
    @Autowired
    ProcurementRequestState state;
    @Autowired
    ProcurementService orders;
    @Autowired
    CurrentUserService current;
    @Autowired
    ContractDemandService demand;
    @Autowired
    JdbcTemplate db;
    @Autowired
    WebApplicationContext context;
    @MockitoBean
    MailTransport transport;
    @MockitoBean
    MailAccountService accounts;

    private Settings settings;
    private long line;
    private long item;
    private long project;
    private final List<Envelope> envelopes = new ArrayList<>();
    private final AtomicInteger sends = new AtomicInteger();

    @BeforeEach
    void setup() {
        tx.executeWithoutResult(status -> {
            var p = new Project();
            p.setDesignation("MAIL-" + UUID.randomUUID().toString().substring(0, 8));
            p.setName("Испытательный проект");
            em.persist(p);
            var product = new CatalogItem();
            product.setDesignation("D-" + p.getDesignation());
            product.setName("Фитинг");
            product.setMeasurementUnit(
                    em.createQuery("select m from MeasurementUnit m where m.name='шт.'", MeasurementUnit.class).getSingleResult());
            em.persist(product);
            var i = new ProjectItem();
            i.setProject(p);
            i.setCatalogItem(product);
            var a = new ProjectItemAllocation();
            a.setProjectItem(i);
            a.setQuantity(BigDecimal.TEN);
            i.getAllocations().add(a);
            em.persist(i);
            em.flush();
            line = TestContract.active(em, p).getId();
            item = i.getId();
            project = p.getId();
        });
        settings = new Settings(current.require().id(), "YANDEX", "Тестовый инженер", "sender@example.test", "sender",
                "smtp.example.test", 465, "TLS", "imap.example.test", 993, "TLS", true, "Sent");
        when(accounts.currentSettings()).thenReturn(java.util.Optional.of(settings));
        when(accounts.currentCredentials()).thenReturn(new Credentials(settings, "fixture-secret"));
        when(transport.captureSentMarker(any())).thenReturn(new MailTransport.MarkerResult(testMarker(), null));
        when(transport.prepare(any(), any())).thenAnswer(call -> {
            Envelope envelope = call.getArgument(1);
            envelopes.add(envelope);
            return new Prepared("<" + UUID.randomUUID() + "@test.invalid>", envelope.subject().getBytes(StandardCharsets.UTF_8));
        });
        doAnswer(call -> {
            sends.incrementAndGet();
            return new SmtpResult(SmtpStatus.SENT, null);
        }).when(transport).send(any(), any());
        doReturn(new CopyResult(CopyStatus.SAVED, null)).when(transport).saveCopy(any(), any(), any());
    }

    private static MailTransport.CopyMarker testMarker() {
        return new MailTransport.CopyMarker("Sent", 42, 10001, "a".repeat(64));
    }

    private long prepare(String format, String addresses) {
        var t = rfq.templates().stream().filter(v -> v.preferredFormat().equals(format)).findFirst().orElseThrow();
        return rfq.prepare(new RfqService.Command(new RfqService.Scope(project, null, null),
                List.of(new RfqService.Selection(line + ":" + item, BigDecimal.TEN, false)), List.of(), addresses, t.id(),
                format, "Уточнение {{contactName}}", t.body())).id();
    }

    private Map<Long, Long> versions(long id) {
        Map<Long, Long> result = new HashMap<>();
        rfq.draft(id).letters().forEach(m -> result.put(m.id(), m.revision()));
        return result;
    }

    private void send(long id, Map<Long, Long> versions) {
        delivery.send(id, versions.keySet(), versions, RfqMailService.senderToken(settings));
    }

    private BigDecimal requested() {
        return demand.calculate(Set.of(line)).products().getFirst().balance().requested();
    }

    @Test
    void smtpUpdatesWorkingPurchaseOnceAndLateResultCannotUndoReset() {
        long purchase = tx.execute(st -> {
            var supplier = new Organization();
            supplier.setName("SMTP-" + project);
            supplier.getRoles().add(OrganizationRole.SUPPLIER);
            em.persist(supplier);
            em.flush();
            var po = new Procurement();
            po.setSupplier(supplier);
            po.setContractLineId(line);
            po = orders.create(project, po);
            var row = new ProcurementLine();
            row.setProjectItem(em.find(ProjectItem.class, item));
            row.setRequestedQuantity(BigDecimal.TEN);
            orders.addLine(project, po.getId(), row, true);
            return po.getId();
        });
        var template = rfq.templates().stream().filter(t -> t.preferredFormat().equals("HTML")).findFirst().orElseThrow();
        var command = new RfqService.Command(new RfqService.Scope(project, null, purchase),
                List.of(new RfqService.Selection(line + ":" + item, BigDecimal.TEN, false)), List.of(), "test@example.test",
                template.id(), "HTML", template.subject(), template.body());
        long first = rfq.prepare(command).id();
        long other = rfq.prepare(command).id();
        send(first, versions(first));
        assertThat(state.summary(purchase).full()).isTrue();
        assertThat(state.summary(purchase).info()).contains("по email", current.require().fullName());
        var letter = rfq.draft(other).letters().getFirst();
        var pending = rfq.claimMail(other, letter.id(), letter.revision(), settings);
        orders.cancelRfqSent(project, purchase);
        assertThat(rfq.finishMail(other, letter.id(), pending.revision(), new SmtpResult(SmtpStatus.SENT, null), true)).isTrue();
        assertThat(requested()).isZero();
        assertThat(state.summary(purchase).info()).contains("Отметка отменена", current.require().fullName());
        assertThat(rfq.draft(other).letters().getFirst().sent()).isTrue();
        assertThat(rfq.draft(first).letters().getFirst().sent()).isTrue();
        verify(transport).send(any(), any());
    }

    @Test
    void partialFailuresPersistExactContentAndCountSuccessfulRequestOnce() {
        long id = prepare("XLSX", "first@example.test,second@example.test,third@example.test");
        var firstDraft = rfq.draft(id);
        var first = firstDraft.letters().getFirst();
        rfq.revise(id, first.id(), "Проверенная тема", "Проверенный текст {{items}}");
        assertThat(requested()).isZero();
        byte[] file;
        try (var stream = rfq.download(id).resource().getInputStream()) {
            file = stream.readAllBytes();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        doAnswer(call -> switch (sends.getAndIncrement()) {
            case 0 -> new SmtpResult(SmtpStatus.SENT, null);
            case 1 -> new SmtpResult(SmtpStatus.ERROR, "Ошибка подключения");
            default -> new SmtpResult(SmtpStatus.UNKNOWN, "Ответ не получен");
        }).when(transport).send(any(), any());
        when(transport.saveCopy(any(), any(), any())).thenReturn(new CopyResult(CopyStatus.ERROR, "IMAP недоступен"));
        Map<Long, Long> versions = versions(id);
        send(id, versions);
        assertThat(requested()).isEqualByComparingTo("10");
        var after = rfq.draft(id).letters();
        assertThat(after).extracting(RfqService.Letter::smtpState).containsExactly("SENT", "ERROR", "UNKNOWN");
        assertThat(after.getFirst().copyState()).isEqualTo("ERROR");
        assertThat(envelopes.getFirst().subject()).isEqualTo("Проверенная тема");
        assertThat(envelopes.getFirst().attachment().data()).isEqualTo(file);
        assertThat(envelopes).extracting(Envelope::to)
                .containsExactlyElementsOf(firstDraft.letters().stream().map(RfqService.Letter::email).toList());
        send(id, versions);
        assertThat(sends.get()).isEqualTo(3);
        byte[] original = db.queryForObject("select mime_snapshot from supplier_request_letters where id=?", byte[].class, first.id());
        doAnswer(call -> {
            Prepared message = call.getArgument(1);
            assertThat(message.mime()).isEqualTo(original);
            assertThat(message.messageId()).isEqualTo(after.getFirst().messageId());
            assertThat((MailTransport.CopyMarker) call.getArgument(2)).isEqualTo(testMarker());
            return new CopyResult(CopyStatus.SAVED, null);
        }).when(transport).saveCopy(any(), any(), any());
        delivery.retryCopy(id, first.id(), after.getFirst().revision());
        assertThat(rfq.draft(id).letters().getFirst().copyState()).isEqualTo("SAVED");
        assertThat(sends.get()).isEqualTo(3);
        var unknown = after.getLast();
        assertThatThrownBy(() -> rfq.revise(id, unknown.id(), "Скрыть", "Ошибка")).isInstanceOf(IllegalArgumentException.class);
        send(id, Map.of(unknown.id(), unknown.revision()));
        assertThat(sends.get()).isEqualTo(3);
        rfq.releaseUnknown(id, unknown.id(), unknown.revision());
        doAnswer(call -> {
            sends.incrementAndGet();
            return new SmtpResult(SmtpStatus.SENT, null);
        }).when(transport).send(any(), any());
        doReturn(new CopyResult(CopyStatus.SAVED, null)).when(transport).saveCopy(any(), any(), any());
        send(id, versions(id));
        assertThat(sends.get()).isEqualTo(5);
        assertThat(requested()).isEqualByComparingTo("10");
        assertThat(rfq.draft(id).letters()).allMatch(RfqService.Letter::sent);
    }

    @Test
    void simultaneousPostsDoNotRepeatSmtpAndClaimCommitsBeforeNetwork() throws Exception {
        long id = prepare("HTML", "race@example.test");
        var versions = versions(id);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            sends.incrementAndGet();
            assertThat(db.queryForObject("select smtp_state from supplier_request_letters where request_id=?", String.class, id))
                    .isEqualTo("SENDING");
            assertThat(db.queryForObject("select copy_uid_validity from supplier_request_letters where request_id=?", Long.class, id))
                    .isEqualTo(42L);
            assertThat(db.queryForObject("select copy_uid_next from supplier_request_letters where request_id=?", Long.class, id))
                    .isEqualTo(10001L);
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Send was not released");
            }
            return new SmtpResult(SmtpStatus.SENT, null);
        }).when(transport).send(any(), any());
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(() -> asAdmin(() -> send(id, versions)));
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                var two = workers.submit(() -> asAdmin(() -> send(id, versions)));
                two.get(5, TimeUnit.SECONDS);
                assertThat(sends.get()).isEqualTo(1);
                assertThat(requested()).isZero();
            } finally {
                release.countDown();
            }
            one.get(10, TimeUnit.SECONDS);
        }
        assertThat(requested()).isEqualByComparingTo("10");
        assertThat(sends.get()).isEqualTo(1);
    }

    @Test
    void previewHttpDoesNotSendAndStaleOrForeignSenderIsRejected() throws Exception {
        long id = prepare("HTML", "web@example.test");
        long letter = rfq.draft(id).letters().getFirst().id();
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        var admin = user("test-admin").roles("ADMIN");
        String path = "/supplier-requests/" + id;
        String html = mvc.perform(get(path).with(admin)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("sender@example.test", "Отправить запрос", "Отметить как отправленный", "revision-" + letter)
                .doesNotContain("fixture-secret");
        assertThat(sends.get()).isZero();
        mvc.perform(post(path + "/send").with(admin).param("letters", Long.toString(letter))).andExpect(status().isForbidden());
        mvc.perform(post(path + "/send").with(admin).with(csrf()).param("letters", Long.toString(letter))
                .param("revision-" + letter, "0").param("senderToken", "tampered")).andExpect(status().isBadRequest());
        mvc.perform(post(path + "/send").with(admin).with(csrf()).param("letters", Long.toString(letter))
                .param("revision-" + letter, "0").param("senderToken", RfqMailService.senderToken(settings)))
                .andExpect(status().is3xxRedirection());
        assertThat(sends.get()).isEqualTo(1);
    }

    @Test
    void manualRegistrationIsConfirmedWithoutMailAccountAndHistoryShowsBothMethods() throws Exception {
        long id = prepare("HTML", "manual@example.test,smtp@example.test");
        var first = rfq.draft(id).letters().getFirst();
        var second = rfq.draft(id).letters().getLast();
        when(accounts.currentSettings()).thenReturn(java.util.Optional.empty());
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        var admin = user("test-admin").roles("ADMIN");
        String path = "/supplier-requests/" + id;
        String detail = mvc.perform(get(path).with(admin)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(detail).contains("Отметить как отправленный").doesNotContain(">Отправить запрос<");
        String receiver = Long.toString(first.id());
        String revision = "revision-" + receiver;
        String initial = Long.toString(first.revision());
        String confirm = mvc.perform(post(path + "/register").with(admin).with(csrf()).param("letters", receiver).param(revision, initial))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(confirm).contains("Электронное письмо отправлено не будет.", "manual@example.test", "Подтвердить отметку")
                .doesNotContain("smtp@example.test");
        assertThat(requested()).isZero();
        mvc.perform(post(path + "/letters/" + receiver + "/revise").with(admin).with(csrf())
                .param("subject", "Уточнение").param("body", "Новый текст {{items}}")).andExpect(status().is3xxRedirection());
        mvc.perform(post(path + "/register").with(admin).with(csrf()).param("letters", receiver).param(revision, initial)
                .param("confirmed", "true")).andExpect(status().isBadRequest());
        assertThat(requested()).isZero();
        String currentRevision = Long.toString(first.revision() + 1);
        for (int repeat = 0; repeat < 2; repeat++) {
            mvc.perform(post(path + "/register").with(admin).with(csrf()).param("letters", receiver).param(revision, currentRevision)
                    .param("confirmed", "true")).andExpect(status().is3xxRedirection());
        }
        detail = mvc.perform(get(path).with(admin)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(detail).contains("Отмечено вручную").doesNotContain("Отправлено через SMTP");
        assertThat(requested()).isEqualByComparingTo("10");
        org.mockito.Mockito.verifyNoInteractions(transport);
        verify(accounts, never()).currentCredentials();
        when(accounts.currentSettings()).thenReturn(java.util.Optional.of(settings));
        mvc.perform(post(path + "/send").with(admin).with(csrf()).param("letters", Long.toString(second.id()))
                .param("revision-" + second.id(), Long.toString(second.revision()))
                .param("senderToken", RfqMailService.senderToken(settings)))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post(path + "/register").with(admin).with(csrf()).param("letters", Long.toString(second.id()))
                .param("revision-" + second.id(), Long.toString(second.revision())).param("confirmed", "true"))
                .andExpect(status().isBadRequest());
        String history = mvc.perform(get("/supplier-requests/history").param("projectId", Long.toString(project)).with(admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(history).contains("SMTP: 1 · Вручную: 1");
        assertThat(requested()).isEqualByComparingTo("10");
        assertThat(sends.get()).isEqualTo(1);
    }

    @Test
    void unknownSmtpNeedsExplicitVerificationAndLateCompletionDoesNotReplaceManualRegistration() {
        long id = prepare("HTML", "ready@example.test,ambiguous@example.test");
        var first = rfq.draft(id).letters().getLast();
        var attempt = rfq.claimMail(id, first.id(), first.revision(), settings);
        var revisions = versions(id);
        var selection = revisions.keySet();
        assertThatThrownBy(() -> rfq.register(id, selection, revisions, true)).isInstanceOf(IllegalArgumentException.class);
        assertThat(rfq.draft(id).letters()).noneMatch(RfqService.Letter::sent);
        rfq.finishMail(id, first.id(), attempt.revision(), new SmtpResult(SmtpStatus.UNKNOWN, "Нет подтверждения"), false);
        assertThatThrownBy(() -> rfq.register(id, selection, revisions, false)).isInstanceOf(IllegalArgumentException.class);
        assertThat(requested()).isZero();
        rfq.register(id, selection, revisions, true);
        assertThat(rfq.finishMail(id, first.id(), attempt.revision(), new SmtpResult(SmtpStatus.SENT, null), true)).isFalse();
        assertThat(rfq.draft(id).letters()).allMatch(m -> m.sendingLabel().equals("Отмечено вручную"));
        assertThat(requested()).isEqualByComparingTo("10");
    }

    @Test
    void abandonedClaimIsNotRetriedWithoutExplicitResolution() {
        long id = prepare("HTML", "stale@example.test");
        var first = rfq.draft(id).letters().getFirst();
        assertThat(rfq.claimMail(id, first.id(), first.revision(), settings)).isNotNull();
        db.update("update supplier_request_letters set smtp_started_at=? where id=?", java.time.OffsetDateTime.now().minusMinutes(16),
                first.id());
        var stale = rfq.draft(id).letters().getFirst();
        assertThat(stale.unknown()).isTrue();
        send(id, versions(id));
        assertThat(sends.get()).isZero();
        assertThat(requested()).isZero();
        assertThat(rfq.draft(id).letters().getFirst().smtpState()).isEqualTo("UNKNOWN");
        rfq.releaseUnknown(id, stale.id(), stale.revision());
        send(id, versions(id));
        assertThat(sends.get()).isEqualTo(1);
        assertThat(requested()).isEqualByComparingTo("10");
    }

    @Test
    void markerFailureDoesNotPreventSmtpAndRetryNeverRepeatsSmtp() {
        long id = prepare("HTML", "marker-failure@example.test");
        when(transport.captureSentMarker(any())).thenReturn(new MailTransport.MarkerResult(null, "IMAP unavailable"));
        send(id, versions(id));
        var after = rfq.draft(id).letters().getFirst();
        assertThat(after.smtpState()).isEqualTo("SENT");
        assertThat(after.copyState()).isEqualTo("ERROR");
        assertThat(after.copyError()).contains("IMAP unavailable");
        assertThat(requested()).isEqualByComparingTo("10");
        assertThat(sends.get()).isEqualTo(1);
        verify(transport, never()).saveCopy(any(), any(), any());
        verify(transport, never()).saveCopy(any(), any());
        when(transport.saveCopy(any(), any())).thenReturn(new CopyResult(CopyStatus.SAVED, null));
        delivery.retryCopy(id, after.id(), after.revision());
        assertThat(rfq.draft(id).letters().getFirst().copyState()).isEqualTo("SAVED");
        assertThat(sends.get()).isEqualTo(1);
    }

    private static void asAdmin(Runnable task) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("test-admin", "",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        try {
            task.run();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
