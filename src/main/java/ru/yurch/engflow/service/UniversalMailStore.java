package ru.yurch.engflow.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailAccountService.Settings;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.mail.MailTransport.CopyMarker;
import ru.yurch.engflow.mail.MailTransport.Prepared;
import ru.yurch.engflow.mail.MailTransport.SmtpStatus;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.UniversalMailService.Batch;
import ru.yurch.engflow.service.UniversalMailService.History;
import ru.yurch.engflow.service.UniversalMailService.Letter;
import ru.yurch.engflow.service.UniversalMailService.Rendered;

/**
 * Local transactional state machine. Network calls are made only after a claim
 * commits.
 */
final class UniversalMailStore {

    record Head(UUID id, String sender, String token, String subject, String body, Long signature, OffsetDateTime created,
            String state, long revision, OffsetDateTime nextAt) {
    }

    record Attempt(int position, long revision, Prepared prepared) {
    }

    record CopyAttempt(long revision, Prepared prepared, CopyMarker marker) {
    }

    private final JdbcTemplate db;
    private final CurrentUserService users;
    private final UniversalMailFiles files;

    UniversalMailStore(JdbcTemplate db, CurrentUserService users, UniversalMailFiles files) {
        this.db = db;
        this.users = users;
        this.files = files;
    }

    Head head(UUID id, boolean forUpdate) {
        return db.query("""
                select id,sender_email,sender_token,source_subject,source_body,signature_id,created_at,phase,revision,next_at
                from universal_mail_batches where id=? and author_id=?
                """ + (forUpdate ? " for update" : ""),
                (r, n) -> new Head(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                        r.getObject(6, Long.class), r.getObject(7, OffsetDateTime.class), r.getString(8), r.getLong(9),
                        r.getObject(10, OffsetDateTime.class)),
                id, users.require().id())
                .stream().findFirst().orElseThrow(() -> new AccessDeniedException("Письмо не найдено или недоступно"));
    }

    void create(UUID id, Settings settings, String subject, String body, Long signature, List<Rendered> letters) {
        long user = users.require().id();
        db.queryForObject("select id from app_users where id=? for update", Long.class, user);
        db.update("delete from universal_mail_batches where author_id=? and phase='PREVIEW' and created_at<?",
                user, OffsetDateTime.now().minusDays(1));
        db.update("""
                insert into universal_mail_batches(id,author_id,sender_email,sender_token,source_subject,source_body,
                signature_id,created_at,phase) values(?,?,?,?,?,?,?,current_timestamp,'PREVIEW')
                """, id, user, settings.email(), MailAccountService.senderToken(settings), subject, body, signature);
        int pos = 0;
        for (var letter : letters) {
            db.update("""
                    insert into universal_mail_letters(batch_id,position_no,recipient_email,recipient_name,organization_name,
                    subject,plain_body,html_body,smtp_state,copy_state) values(?,?,?,?,?,?,?,?,'READY','NONE')
                    """, id, ++pos, letter.email(), value(letter.name()), value(letter.organization()), letter.subject(),
                    letter.plain(), letter.html());
        }
    }

    private static String value(String text) {
        return text == null ? "" : text;
    }

    Batch read(UUID id) {
        var h = head(id, false);
        var letters = db.query("""
                select position_no,recipient_email,recipient_name,organization_name,subject,plain_body,html_body,
                smtp_state,copy_state,coalesce(copy_error,smtp_error),revision,started_at,copy_started_at from universal_mail_letters
                where batch_id=? order by position_no
                """, UniversalMailStore::readLetter, id);
        return new Batch(id, h.sender(), h.subject(), h.body(), h.signature(), h.created(), h.state(), h.revision(),
                letters, files.list(id));
    }

    private static Letter readLetter(ResultSet r, int row) throws SQLException {
        String smtp = r.getString(8);
        String copy = r.getString(9);
        String error = r.getString(10);
        if ("SENDING".equals(smtp) && stale(r.getObject(12, OffsetDateTime.class))) {
            smtp = "UNKNOWN";
            error = "SMTP не подтвердил результат. Повторная отправка заблокирована.";
        }
        if ("SAVING".equals(copy) && stale(r.getObject(13, OffsetDateTime.class))) {
            copy = "ERROR";
            error = "Сохранение копии не подтверждено. Можно повторить только сохранение.";
        }
        return new Letter(r.getInt(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getString(6),
                r.getString(7), smtp, copy, error, r.getLong(11));
    }

    List<History> history() {
        return db.query("""
                select b.id,b.source_subject,b.created_at,b.phase,sum(case when l.smtp_state='READY' then 0 else 1 end),
                sum(case when l.smtp_state='SENT' then 1 else 0 end)
                from universal_mail_batches b join universal_mail_letters l on l.batch_id=b.id
                where b.author_id=? and b.phase<>'PREVIEW'
                group by b.id,b.source_subject,b.created_at,b.phase order by b.created_at desc,b.id desc
                """, (r, n) -> new History(r.getObject(1, UUID.class), r.getString(2), r.getObject(3, OffsetDateTime.class),
                r.getInt(5), r.getInt(6), r.getString(4)), users.require().id());
    }

    private static boolean stale(OffsetDateTime time) {
        return time != null && time.isBefore(OffsetDateTime.now().minusMinutes(15));
    }

    private void recover(UUID id) {
        var before = OffsetDateTime.now().minusMinutes(15);
        int uncertain = db.update("""
                update universal_mail_letters set smtp_state='UNKNOWN',smtp_error=?
                where batch_id=? and smtp_state='SENDING' and started_at<?
                """, "SMTP не подтвердил результат. Повторная отправка заблокирована.", id, before);
        db.update("""
                update universal_mail_letters set copy_state='ERROR',copy_error=?
                where batch_id=? and ((copy_state='SAVING' and copy_started_at<?) or (copy_state='PENDING' and accepted_at<?))
                """, "Сохранение копии не подтверждено.", id, before, before);
        if (uncertain > 0) {
            pause(id, "PAUSED");
        }
    }

    void start(UUID id, long revision, Collection<Integer> selected, Settings settings) {
        var h = head(id, true);
        recover(id);
        h = head(id, false);
        if (h.revision() != revision || "RUNNING".equals(h.state())) {
            return;
        }
        checkSender(h, settings);
        if ("PREVIEW".equals(h.state()) && h.created().isBefore(OffsetDateTime.now().minusDays(1))) {
            throw new IllegalStateException("Срок предпросмотра истёк. Подготовьте новое письмо.");
        }
        if (selected == null || selected.isEmpty() || selected.size() > 100 || selected.stream().anyMatch(i -> i == null || i < 1)
                || new HashSet<>(selected).size() != selected.size()) {
            throw new IllegalArgumentException("Выберите получателей из этого предпросмотра");
        }
        if (busy(id)) {
            return;
        }
        for (Integer pos : selected) {
            int changed = db.update("""
                    update universal_mail_letters set smtp_state='QUEUED',smtp_error=null
                    where batch_id=? and position_no=? and smtp_state in ('READY','ERROR','STOPPED')
                    """, id, pos);
            if (changed != 1) {
                throw new IllegalArgumentException("В выборке есть недоступное, уже отправленное или неподтверждённое письмо");
            }
        }
        db.update("update universal_mail_batches set phase='RUNNING',revision=revision+1 where id=?", id);
    }

    static void checkSender(Head h, Settings settings) {
        if (!MailAccountService.senderToken(settings).equals(h.token())) {
            throw new IllegalStateException("Отправитель изменился. Подготовьте новый предпросмотр.");
        }
    }

    private boolean busy(UUID id) {
        return Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from universal_mail_letters where batch_id=?
                and (smtp_state='SENDING' or copy_state in ('PENDING','SAVING')))
                """, Boolean.class, id));
    }

    void stop(UUID id) {
        var h = head(id, true);
        recover(id);
        if ("RUNNING".equals(h.state())) {
            pause(id, "STOPPED");
        }
    }

    private void pause(UUID id, String phase) {
        db.update("update universal_mail_letters set smtp_state='STOPPED' where batch_id=? and smtp_state='QUEUED'", id);
        db.update("update universal_mail_batches set phase=?,revision=revision+1 where id=?", phase, id);
    }

    private void failBeforeClaim(UUID id, int position, String reason) {
        db.update("update universal_mail_letters set smtp_state='ERROR',smtp_error=? where batch_id=? and position_no=?",
                limited(reason), id, position);
        pause(id, "PAUSED");
    }

    Attempt claim(UUID id, long revision, Settings settings, MailTransport transport, String accountError) {
        head(id, true);
        recover(id);
        var h = head(id, false);
        if (h.revision() != revision || !"RUNNING".equals(h.state()) || busy(id)
                || h.nextAt() != null && h.nextAt().isAfter(OffsetDateTime.now())) {
            return null;
        }
        var rows = db.query("""
                select position_no,recipient_email,recipient_name,subject,plain_body,html_body,revision from universal_mail_letters
                where batch_id=? and smtp_state='QUEUED' order by position_no limit 1
                """, (r, n) -> new Queued(r.getInt(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                r.getString(6), r.getLong(7)), id);
        if (rows.isEmpty()) {
            complete(id);
            return null;
        }
        var letter = rows.getFirst();
        if (settings == null) {
            failBeforeClaim(id, letter.position(), accountError);
            return null;
        }
        try {
            checkSender(h, settings);
            var contents = files.content(id);
            var prepared = transport.prepareIndividual(settings, letter.email(), letter.name(), letter.subject(),
                    letter.plain(), letter.html(), contents);
            byte[] mime = prepared.mime();
            if (mime.length > UniversalMailWire.LIMIT) {
                throw new IllegalArgumentException("Размер готового письма превышает 24 МиБ");
            }
            byte[] slices = settings.saveSent() ? UniversalMailWire.pack(mime, contents) : null;
            db.update("""
                    update universal_mail_letters set smtp_state='SENDING',revision=revision+1,started_at=current_timestamp,
                    copy_state='NONE',copy_error=null,smtp_error=null,copy_folder=null,copy_uid_validity=null,copy_uid_next=null,
                    copy_mailbox_token=null, message_id=?,mime_parts=? where batch_id=? and position_no=?
                    """, prepared.messageId(), slices, id, letter.position());
            db.update("update universal_mail_batches set revision=revision+1 where id=?", id);
            return new Attempt(letter.position(), letter.revision() + 1, prepared);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            failBeforeClaim(id, letter.position(), ex.getMessage());
            return null;
        }
    }

    private record Queued(int position, String email, String name, String subject, String plain, String html, long revision) {
    }

    boolean marker(UUID id, Attempt a, CopyMarker marker) {
        head(id, true);
        return db.update("""
                update universal_mail_letters set copy_folder=?,copy_uid_validity=?,copy_uid_next=?,copy_mailbox_token=?
                where batch_id=? and position_no=? and revision=? and smtp_state='SENDING'
                """, marker.folder(), marker.uidValidity(), marker.nextUid(), marker.mailboxToken(), id, a.position(), a.revision()) == 1;
    }

    boolean finish(UUID id, Attempt a, MailTransport.SmtpResult result, boolean save, long delay) {
        var h = head(id, true);
        boolean sent = result.status() == SmtpStatus.SENT;
        boolean copy = sent && save;
        int changed = db.update("""
                update universal_mail_letters set smtp_state=?,smtp_error=?,accepted_at=?,copy_state=?,
                mime_parts=case when ? then mime_parts else null end
                where batch_id=? and position_no=? and revision=? and smtp_state in ('SENDING','UNKNOWN')
                """, result.status().name(), limited(result.error()), sent ? OffsetDateTime.now() : null,
                copy ? "PENDING" : (sent ? "DISABLED" : "NONE"), copy, id, a.position(), a.revision());
        if (changed == 1) {
            if (!sent && "RUNNING".equals(h.state())) {
                pause(id, "PAUSED");
            } else {
                db.update("update universal_mail_batches set revision=revision+1,next_at=? where id=?",
                        OffsetDateTime.now().plusNanos(delay * 1000000), id);
                if (!copy) {
                    complete(id);
                }
            }
        }
        return changed == 1 && copy;
    }

    private void complete(UUID id) {
        db.update("""
                update universal_mail_batches set revision=revision+1,phase='DONE' where id=? and phase='RUNNING'
                and not exists(select 1 from universal_mail_letters where batch_id=? and
                (smtp_state in ('SENDING','QUEUED') or copy_state in ('PENDING','SAVING')))
                """, id, id);
    }

    CopyAttempt claimCopy(UUID id, int pos, long revision, Settings settings) {
        var h = head(id, true);
        recover(id);
        if (!h.sender().equalsIgnoreCase(settings.email())) {
            throw new IllegalArgumentException("Для копии подключите исходный почтовый аккаунт");
        }
        // The letter revision protects a repeated retry POST; the same Message-ID
        // and wire bytes are restored, but the SMTP transport is never invoked.
        int updated = db.update("""
                update universal_mail_letters set revision=revision+1,copy_state='SAVING',copy_started_at=current_timestamp
                where batch_id=? and position_no=? and revision=? and smtp_state='SENT' and copy_state in ('PENDING','ERROR')
                """, id, pos, revision);
        if (updated != 1) {
            return null;
        }
        var contents = files.content(id);
        return db.queryForObject("""
                select revision,message_id,mime_parts,copy_folder,copy_uid_validity,copy_uid_next,copy_mailbox_token
                from universal_mail_letters where batch_id=? and position_no=?
                """, (r, n) -> readCopy(r, contents), id, pos);
    }

    private static CopyAttempt readCopy(ResultSet r, List<MailTransport.Attachment> contents) throws SQLException {
        var prepared = new Prepared(r.getString(2), UniversalMailWire.restore(r.getBytes(3), contents));
        var marker = r.getString(4) == null ? null : new CopyMarker(r.getString(4), r.getLong(5), r.getLong(6), r.getString(7));
        return new CopyAttempt(r.getLong(1), prepared, marker);
    }

    void finishCopy(UUID id, int pos, long revision, MailTransport.CopyResult result) {
        head(id, true);
        boolean saved = result.status() == MailTransport.CopyStatus.SAVED;
        db.update("""
                update universal_mail_letters set copy_state=?,copy_error=?,mime_parts=case when ? then null else mime_parts end
                where batch_id=? and position_no=? and revision=? and copy_state='SAVING'
                """, result.status().name(), limited(result.error()), saved, id, pos, revision);
        complete(id);
    }

    private static String limited(String value) {
        return value != null && value.length() > 512 ? value.substring(0, 512) : value;
    }
}
