package ru.yurch.engflow.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import ru.yurch.engflow.mail.MailAccountService.Settings;
import ru.yurch.engflow.mail.MailTransport.CopyMarker;
import ru.yurch.engflow.mail.MailTransport.CopyResult;
import ru.yurch.engflow.mail.MailTransport.CopyStatus;
import ru.yurch.engflow.mail.MailTransport.Prepared;
import ru.yurch.engflow.mail.MailTransport.SmtpResult;
import ru.yurch.engflow.mail.MailTransport.SmtpStatus;
import ru.yurch.engflow.security.AccessService;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.InvoiceLetterComposer.Bill;
import ru.yurch.engflow.service.InvoicePaymentMailService.Snapshot;

/**
 * Durable claim, immutable message and the invoice/project links. No network
 * calls within these transactions.
 */
@Component
class InvoiceMailStore {

    private final JdbcTemplate db;
    private final CurrentUserService users;
    private final AccessService access;
    private final SupplierInvoiceService invoices;

    InvoiceMailStore(JdbcTemplate db, CurrentUserService users, AccessService access, SupplierInvoiceService invoices) {
        this.db = db;
        this.users = users;
        this.access = access;
        this.invoices = invoices;
    }

    void requireWriter() {
        if (!access.admin() && !access.lead()) {
            throw denied();
        }
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Недостаточно прав для работы с письмом");
    }

    void lockInvoices(Collection<Long> ids) {
        for (Long id : ids.stream().distinct().sorted().toList()) {
            if (db.queryForList("select id from supplier_invoices where id=? for update", Long.class, id).isEmpty()) {
                throw new IllegalArgumentException("Счёт больше не доступен");
            }
        }
        for (Long id : ids) {
            if (!access.invoice(id)) {
                throw denied();
            }
        }
    }

    boolean uncertain(long invoiceId) {
        return Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from invoice_mail_bills l join invoice_mail_batches b on b.id=l.batch_id
                where l.invoice_id=? and b.smtp_state in ('UNKNOWN','SENDING','SENT'))
                """, Boolean.class, invoiceId));
    }

    void verifyNotSending(long invoiceId) {
        requireNotSending(db, invoiceId);
    }

    static void requireNotSending(JdbcTemplate db, long invoiceId) {
        if (isSending(db, invoiceId)) {
            throw new IllegalStateException("Отправка счёта уже выполняется");
        }
    }

    static boolean isSending(JdbcTemplate db, long invoiceId) {
        return Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from invoice_mail_bills l join invoice_mail_batches b on b.id=l.batch_id
                where l.invoice_id=? and b.smtp_state='SENDING' and b.smtp_started_at>=?)
                """, Boolean.class, invoiceId, OffsetDateTime.now().minusMinutes(15)));
    }

    void validateBill(long id) {
        var invoice = invoices.find(id);
        if (invoice.getPaymentSubmittedDate() == null && invoice.getPaidDate() == null) {
            invoices.validateSubmission(invoice);
        }
    }

    void create(Snapshot draft, String senderToken, String sourceToken, List<Long> projects) {
        db.update("delete from invoice_mail_batches where author_id=? and smtp_state='NONE' and created_at<?",
                draft.authorId(), OffsetDateTime.now().minusDays(1));
        db.update("""
                insert into invoice_mail_batches(id,author_id,author_name,sender_email,sender_token,recipients,subject,plain_body,
                html_body,source_token,created_at,smtp_state,copy_state) values(?,?,?,?,?,?,?,?,?,?,?,'NONE','NONE')
                """, draft.id(), draft.authorId(), draft.author(), draft.sender(), senderToken, draft.recipients(), draft.subject(),
                draft.plain(), draft.html(), sourceToken, draft.createdAt());
        for (var bill : draft.bills()) {
            db.update("""
                    insert into invoice_mail_bills(batch_id,invoice_id,invoice_label,filename,size_bytes,repeat_bill,payment_revision)
                    values(?,?,?,?,?,?,(select coalesce(max(id),0) from invoice_payment_cancellations where invoice_id=?))
                    """, draft.id(), bill.id(), bill.label(), bill.filename(), bill.size(), bill.repeat(), bill.id());
        }
        for (Long project : projects.stream().distinct().toList()) {
            db.update("insert into invoice_mail_projects(batch_id,project_id) values(?,?)", draft.id(), project);
        }
    }

    private void lock(UUID id) {
        if (db.queryForList("select id from invoice_mail_batches where id=? for update", UUID.class, id).isEmpty()) {
            throw new IllegalArgumentException("Письмо не найдено");
        }
    }

    boolean visible(Snapshot value) {
        var user = users.require();
        if ("NONE".equals(value.smtpState()) && value.authorId() != user.id()) {
            return false;
        }
        if (access.admin() || access.accountant() && !"NONE".equals(value.smtpState())) {
            return true;
        }
        return access.lead() && value.bills().stream().allMatch(bill -> access.invoice(bill.id()))
                && db.queryForList("select project_id from invoice_mail_projects where batch_id=?", Long.class, value.id())
                        .stream().allMatch(access::project);
    }

    Snapshot owned(UUID id, boolean forUpdate) {
        requireWriter();
        if (forUpdate) {
            lock(id);
        }
        var snap = get(id);
        if (snap.authorId() != users.require().id() || !snap.bills().stream().allMatch(bill -> access.invoice(bill.id()))
                || !db.queryForList("select project_id from invoice_mail_projects where batch_id=?", Long.class, id)
                        .stream().allMatch(access::project)) {
            throw denied();
        }
        return snap;
    }

    Snapshot get(UUID id) {
        var result = read(id);
        if (!visible(result)) {
            throw denied();
        }
        return result;
    }

    List<Snapshot> history(long invoiceId) {
        users.require();
        if (!(access.pay() || access.invoice(invoiceId))) {
            throw denied();
        }
        return db.queryForList("""
                select b.id from invoice_mail_batches b join invoice_mail_bills l on b.id=l.batch_id
                where l.invoice_id=? and b.smtp_state<>'NONE' order by b.smtp_started_at desc,b.id
                """, UUID.class, invoiceId).stream().map(this::read).filter(this::visible).toList();
    }

    private Snapshot read(UUID id) {
        List<Bill> bills = db.query("""
                select invoice_id,invoice_label,filename,size_bytes,repeat_bill from invoice_mail_bills where batch_id=? order by invoice_id
                """, (rs, row) -> new Bill(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), true, rs.getBoolean(5)), id);
        return db.query("""
                select author_id,author_name,sender_email,recipients,subject,plain_body,html_body,created_at,smtp_state,copy_state,
                smtp_started_at,copy_started_at,coalesce(copy_error,smtp_error) error_text,accepted_at from invoice_mail_batches where id=?
                """, (rs, row) -> snapshot(rs, id, bills), id).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Письмо не найдено"));
    }

    private static Snapshot snapshot(ResultSet rs, UUID id, List<Bill> bills) throws SQLException {
        String smtp = rs.getString("smtp_state");
        String copy = rs.getString("copy_state");
        String error = rs.getString("error_text");
        if ("SENDING".equals(smtp) && stale(rs.getObject("smtp_started_at", OffsetDateTime.class))) {
            smtp = "UNKNOWN";
            error = "Ответ SMTP не подтверждён. Проверьте ящик перед новой отправкой.";
        }
        if ("SAVING".equals(copy) && stale(rs.getObject("copy_started_at", OffsetDateTime.class))) {
            copy = "ERROR";
            error = "Результат сохранения копии не подтверждён.";
        }
        OffsetDateTime time = rs.getObject("accepted_at", OffsetDateTime.class);
        if (time == null) {
            time = rs.getObject("smtp_started_at", OffsetDateTime.class);
        }
        return new Snapshot(id, rs.getString("sender_email"), rs.getString("recipients"), rs.getString("subject"),
                rs.getString("plain_body"), rs.getString("html_body"), bills, bills.stream().anyMatch(Bill::repeat), smtp, copy,
                error, time == null ? rs.getObject("created_at", OffsetDateTime.class) : time, rs.getString("author_name"),
                rs.getLong("author_id"));
    }

    private static boolean stale(OffsetDateTime time) {
        return time != null && time.isBefore(OffsetDateTime.now().minusMinutes(15));
    }

    void checkTokens(UUID id, String senderToken, String sourceToken) {
        if (!Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from invoice_mail_batches b where b.id=? and b.sender_token=? and b.source_token=?
                and not exists(select 1 from invoice_mail_bills l where l.batch_id=b.id and l.payment_revision<>
                (select coalesce(max(c.id),0) from invoice_payment_cancellations c where c.invoice_id=l.invoice_id)))
                """, Boolean.class, id, senderToken, sourceToken))) {
            throw new IllegalStateException("Изменились отправитель, статус, распределение или файлы счетов. Сформируйте письмо заново.");
        }
    }

    void claim(UUID id, Prepared mail) {
        db.update("""
                update invoice_mail_batches set message_id=?,mime_snapshot=?,smtp_state='SENDING',smtp_started_at=current_timestamp
                where id=? and smtp_state='NONE'
                """, mail.messageId(), mail.mime(), id);
    }

    void recordMarker(UUID id, CopyMarker marker) {
        db.update("""
                update invoice_mail_batches set copy_folder=?,copy_uid_validity=?,copy_uid_next=?,copy_mailbox_token=?
                where id=? and smtp_state='SENDING'
                """, marker.folder(), marker.uidValidity(), marker.nextUid(), marker.mailboxToken(), id);
    }

    void finish(UUID id, SmtpResult result, boolean saveCopy) {
        lock(id);
        var snap = read(id);
        if (!"SENDING".equals(snap.smtpState()) && !"UNKNOWN".equals(snap.smtpState())) {
            return;
        }
        boolean sent = result.status() == SmtpStatus.SENT;
        var now = OffsetDateTime.now();
        int changed = db.update("""
                update invoice_mail_batches set smtp_state=?,smtp_error=?,accepted_at=?,copy_state=? where id=? and smtp_state='SENDING'
                """, result.status().name(), truncate(result.error()), sent ? now : null,
                sent ? (saveCopy ? "PENDING" : "DISABLED") : "NONE",
                id);
        if (changed == 1 && sent) {
            for (var bill : snap.bills()) {
                if (db.queryForList("select id from supplier_invoices where id=? for update", Long.class, bill.id()).isEmpty()) {
                    continue;
                }
                // A late SMTP acceptance remains a historical fact. It may not reopen a later
                // cancellation.
                if (Boolean.TRUE.equals(db.queryForObject("""
                        select l.payment_revision=(select coalesce(max(c.id),0) from invoice_payment_cancellations c
                        where c.invoice_id=l.invoice_id) from invoice_mail_bills l where l.batch_id=? and l.invoice_id=?
                        """, Boolean.class, id, bill.id()))) {
                    invoices.submittedByMail(bill.id(), snap.authorId(), snap.author(), now);
                }
            }
        }
    }

    record CopyAttempt(long revision, Prepared prepared, CopyMarker marker) {
    }

    CopyAttempt claimCopy(UUID id, Settings settings) {
        var snap = owned(id, true);
        if (!snap.sender().equalsIgnoreCase(settings.email()) || settings.userId() != snap.authorId()) {
            throw new IllegalArgumentException("Для копии подключите исходный почтовый аккаунт");
        }
        if (!"SENT".equals(snap.smtpState()) || !List.of("PENDING", "ERROR").contains(snap.copyState())) {
            return null;
        }
        db.update(
                """
                        update invoice_mail_batches set copy_state='SAVING',copy_started_at=current_timestamp,copy_revision=copy_revision+1
                        where id=?
                        """,
                id);
        return db.queryForObject("""
                select copy_revision,message_id,mime_snapshot,copy_folder,copy_uid_validity,copy_uid_next,copy_mailbox_token
                from invoice_mail_batches where id=?
                """, (rs, row) -> new CopyAttempt(rs.getLong(1), new Prepared(rs.getString(2), rs.getBytes(3)),
                rs.getString(4) == null ? null : new CopyMarker(rs.getString(4), rs.getLong(5), rs.getLong(6), rs.getString(7))), id);
    }

    void finishCopy(UUID id, long revision, CopyResult result) {
        db.update("""
                update invoice_mail_batches set copy_state=?,copy_error=? where id=? and copy_state='SAVING' and copy_revision=?
                """, result.status() == CopyStatus.SAVED ? "SAVED" : "ERROR", truncate(result.error()), id, revision);
    }

    private static String truncate(String value) {
        return value != null && value.length() > 512 ? value.substring(0, 512) : value;
    }
}
