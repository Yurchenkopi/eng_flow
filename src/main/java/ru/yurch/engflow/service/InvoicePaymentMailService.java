package ru.yurch.engflow.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailAccountService.Credentials;
import ru.yurch.engflow.mail.MailAccountService.Settings;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.mail.OutgoingDelivery;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.InvoiceLetterComposer.Bill;
import ru.yurch.engflow.service.InvoiceLetterComposer.Composition;

@Service
public class InvoicePaymentMailService {

    public record Snapshot(UUID id, String sender, String recipients, String subject, String plain, String html, List<Bill> bills,
            boolean repeat, String smtpState, String copyState, String error, OffsetDateTime createdAt, String author, long authorId) {
    }

    private final InvoiceMailStore store;
    private final InvoiceLetterComposer composer;
    private final MailAccountService accounts;
    private final CurrentUserService users;
    private final RfqService rfq;
    private final MailTransport transport;
    private final OutgoingDelivery delivery;
    private final TransactionTemplate tx;

    public InvoicePaymentMailService(
            InvoiceMailStore store,
            InvoiceLetterComposer composer,
            MailAccountService accounts,
            CurrentUserService users,
            RfqService rfq,
            MailTransport transport,
            OutgoingDelivery delivery,
            PlatformTransactionManager transactions) {
        this.store = store;
        this.composer = composer;
        this.accounts = accounts;
        this.users = users;
        this.rfq = rfq;
        this.transport = transport;
        this.delivery = delivery;
        tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Preview creates an expiring confirmation, not a submission or an entry in the
     * sent history.
     */
    @Transactional
    public Snapshot preview(Collection<Long> invoiceIds, String recipients, String subject, String body, Long signatureId) {
        store.requireWriter();
        if (invoiceIds == null || invoiceIds.isEmpty() || invoiceIds.stream().anyMatch(id -> id == null || id < 1)) {
            throw new IllegalArgumentException("Выберите счета для отправки");
        }
        var ids = invoiceIds.stream().distinct().sorted().toList();
        if (ids.size() > 100) {
            throw new IllegalArgumentException("Выберите не более 100 счетов за раз");
        }
        if (recipients == null || recipients.length() > 8000) {
            throw new IllegalArgumentException("Проверьте список получателей");
        }
        var addresses = RfqDocuments.recipients(List.of(), recipients).stream().map(RfqDocuments.Recipient::email).toList();
        if (addresses.isEmpty() || addresses.size() > 30) {
            throw new IllegalArgumentException("Укажите от 1 до 30 получателей");
        }
        if (subject == null || subject.isBlank() || subject.length() > 512 || subject.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Укажите тему письма одной строкой до 512 символов");
        }
        String text = body == null ? "" : body;
        if (text.length() > 200000) {
            throw new IllegalArgumentException("Содержание письма слишком длинное");
        }
        var user = users.require();
        var account = accounts.currentSettings().orElseThrow(() -> new IllegalArgumentException(
                "Сначала настройте персональную почту в профиле"));
        String signature = signatureId == null || signatureId == 0
                ? ""
                : rfq.signatures().stream()
                        .filter(s -> s.id() == signatureId.longValue()).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Подпись недоступна")).body();
        store.lockInvoices(ids);
        var composition = composer.compose(ids);
        ids.forEach(store::validateBill);
        var bills = composition.bills().stream()
                .map(b -> new Bill(b.id(), b.label(), b.filename(), b.size(), b.available(), b.repeat() || store.uncertain(b.id())))
                .toList();
        var token = fingerprint(composition, composer.attachments(ids));
        var snap = new Snapshot(UUID.randomUUID(), account.email(), String.join(", ", addresses), subject.strip(),
                composer.plain(text, signature), composer.html(text, signature), bills, bills.stream().anyMatch(Bill::repeat),
                "NONE", "NONE", null, OffsetDateTime.now(), user.fullName(), user.id());
        store.create(snap, RfqMailService.senderToken(account), token, composition.projectIds());
        return snap;
    }

    public Snapshot get(UUID id) {
        return store.get(id);
    }

    public List<Snapshot> history(long invoiceId) {
        return store.history(invoiceId);
    }

    /**
     * Network activity is outside every DB transaction. A repeated POST cannot
     * reclaim a batch.
     */
    public Snapshot send(UUID id, boolean confirmRepeat) {
        Snapshot original = store.owned(id, false);
        if (!"NONE".equals(original.smtpState())) {
            return original;
        }
        var credentials = accounts.currentCredentials();
        var prepared = tx.execute(status -> claim(id, credentials.settings(), confirmRepeat));
        if (prepared != null) {
            var result = delivery.send(credentials, prepared, marker -> {
                tx.executeWithoutResult(status -> store.recordMarker(id, marker));
                return true;
            });
            if (result != null) {
                tx.executeWithoutResult(status -> store.finish(id, result.smtp(), credentials.settings().saveSent()));
                if (result.smtp().status() == MailTransport.SmtpStatus.SENT && credentials.settings().saveSent()) {
                    copy(id, credentials, result.markerError());
                }
            }
        }
        return get(id);
    }

    private MailTransport.Prepared claim(UUID id, Settings settings, boolean confirmRepeat) {
        Snapshot draft = store.owned(id, true);
        if (!"NONE".equals(draft.smtpState())) {
            return null;
        }
        if (draft.createdAt().isBefore(OffsetDateTime.now().minusDays(1))) {
            throw new IllegalStateException("Срок предпросмотра истёк. Подготовьте письмо заново");
        }
        var confirmedBills = draft.bills().stream().filter(Bill::repeat).map(Bill::id).collect(java.util.stream.Collectors.toSet());
        var ids = draft.bills().stream().map(Bill::id).sorted().toList();
        store.lockInvoices(ids);
        var current = composer.compose(ids);
        for (Bill bill : current.bills()) {
            store.verifyNotSending(bill.id());
            store.validateBill(bill.id());
            if ((bill.repeat() || store.uncertain(bill.id())) && !(confirmRepeat && confirmedBills.contains(bill.id()))) {
                throw new IllegalArgumentException("Счёт уже передавался либо результат не подтверждён. Проверьте ящик и подтвердите "
                        + "повторную отправку в новом предпросмотре.");
            }
        }
        var files = composer.attachments(ids);
        store.checkTokens(id, RfqMailService.senderToken(settings), fingerprint(current, files));
        var to = RfqDocuments.recipients(List.of(), draft.recipients()).stream().map(RfqDocuments.Recipient::email).toList();
        var prepared = transport.prepare(settings, to, draft.subject(), draft.plain(), draft.html(), files);
        store.claim(id, prepared);
        return prepared;
    }

    public Snapshot retryCopy(UUID id) {
        store.owned(id, false);
        copy(id, accounts.currentCredentials(), null);
        return get(id);
    }

    private void copy(UUID id, Credentials credentials, String markerError) {
        var attempt = tx.execute(status -> store.claimCopy(id, credentials.settings()));
        if (attempt != null) {
            var result = delivery.copy(credentials, attempt.prepared(), attempt.marker(), markerError);
            tx.executeWithoutResult(status -> store.finishCopy(id, attempt.revision(), result));
        }
    }

    private static String fingerprint(Composition source, List<MailTransport.Attachment> files) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            update(hash, source.subject());
            update(hash, source.body());
            source.projectIds().stream().sorted().forEach(p -> update(hash, p.toString()));
            for (var bill : source.bills()) {
                update(hash, Long.toString(bill.id()));
                update(hash, bill.label());
                update(hash, bill.filename());
                update(hash, Long.toString(bill.size()));
            }
            for (var file : files) {
                update(hash, file.filename());
                update(hash, file.contentType());
                byte[] bytes = file.data();
                hash.update(ByteBuffer.allocate(Long.BYTES).putLong(bytes.length).array());
                hash.update(bytes);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static void update(MessageDigest hash, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        hash.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        hash.update(bytes);
    }
}
