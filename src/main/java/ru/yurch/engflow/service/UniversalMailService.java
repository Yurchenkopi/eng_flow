package ru.yurch.engflow.service;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.mail.OutgoingDelivery;
import ru.yurch.engflow.security.CurrentUserService;

/**
 * Personalized, independent correspondence. Never writes to a business
 * document.
 */
@Service
public class UniversalMailService {

    /**
     * Only construct from the server-side renderer, never from HTML submitted by
     * the browser.
     */
    public record Rendered(String email, String name, String organization, String subject, String plain, String html) {
    }

    public record FileInfo(int position, String filename, long size, boolean inlineImage) {

        public FileInfo(int position, String filename, long size) {
            this(position, filename, size, false);
        }
    }

    public record Letter(int position, String email, String name, String organization, String subject, String plain,
            String html, String smtpState, String copyState, String error, long revision) {
    }

    public record Batch(UUID id, String sender, String sourceSubject, String sourceBody, Long signatureId,
            OffsetDateTime createdAt, String state, long revision, List<Letter> letters, List<FileInfo> files) {
    }

    public record History(UUID id, String subject, OffsetDateTime createdAt, int total, int accepted, String state) {
    }

    private final UniversalMailFiles files;
    private final UniversalMailStore store;
    private final MailAccountService accounts;
    private final MailTransport transport;
    private final OutgoingDelivery delivery;
    private final TransactionTemplate tx;
    private final long delay;

    public UniversalMailService(
            JdbcTemplate db,
            CurrentUserService users,
            MailAccountService accounts,
            MailTransport transport,
            OutgoingDelivery delivery,
            PlatformTransactionManager transactions,
            @Value("${engflow.mail.universal-delay-ms:2000}") long delay) {
        this.files = new UniversalMailFiles(db);
        this.store = new UniversalMailStore(db, users, files);
        this.accounts = accounts;
        this.transport = transport;
        this.delivery = delivery;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        if (delay < 0 || delay > 60000) {
            throw new IllegalArgumentException("Задержка между письмами должна быть от 0 до 60000 мс");
        }
        this.delay = delay;
    }

    @Transactional
    public Batch preview(
            String sourceSubject,
            String sourceBody,
            Long signatureId,
            List<Rendered> letters,
            List<MultipartFile> uploads,
            UUID reuseFrom,
            List<Integer> retained) {
        return preview(sourceSubject, sourceBody, signatureId, letters, uploads, reuseFrom, retained, null, false);
    }

    @Transactional
    public Batch preview(
            String sourceSubject,
            String sourceBody,
            Long signatureId,
            List<Rendered> letters,
            List<MultipartFile> uploads,
            UUID reuseFrom,
            List<Integer> retained,
            MultipartFile inlineUpload,
            boolean retainInline) {
        validate(sourceSubject, sourceBody, letters);
        var settings = accounts.currentSettings()
                .orElseThrow(() -> new IllegalArgumentException("Сначала настройте персональную почту в профиле"));
        if (reuseFrom != null) {
            store.head(reuseFrom, true);
        }
        UUID id = UUID.randomUUID();
        store.create(id, settings, sourceSubject, sourceBody, signatureId, letters);
        files.save(id, uploads, reuseFrom, retained, inlineUpload, retainInline);
        validateInline(sourceSubject, sourceBody, letters, files.list(id).stream().anyMatch(FileInfo::inlineImage));
        files.checkWireBound(id, letters);
        return store.read(id);
    }

    private static int occurrences(String text, String token) {
        int count = 0;
        for (int index = text.indexOf(token); index >= 0; index = text.indexOf(token, index + token.length())) {
            count++;
        }
        return count;
    }

    private static void validateInline(String subject, String body, List<Rendered> letters, boolean image) {
        String marker = UniversalLetterComposer.INLINE_MARKER;
        if (subject.contains(marker) || occurrences(body, marker) != (image ? 1 : 0)) {
            throw new IllegalArgumentException(image
                    ? "Вставьте {{image}} в текст письма один раз"
                    : "Для переменной {{image}} выберите открытку JPG или PNG");
        }
        for (var letter : letters) {
            String cid = "src=\"cid:" + UniversalLetterComposer.INLINE_CID + "\"";
            int expected = image ? 1 : 0;
            if (occurrences(letter.html(), cid) != expected) {
                throw new IllegalArgumentException("Проверьте отображение встроенного изображения в письме");
            }
        }
    }

    private static void validate(String subject, String body, List<Rendered> letters) {
        if (subject == null || subject.isBlank() || subject.length() > 512 || subject.chars().anyMatch(Character::isISOControl)
                || body == null || body.length() > 50000 || letters == null || letters.isEmpty() || letters.size() > 100) {
            throw new IllegalArgumentException("Проверьте тему, текст и количество получателей (от 1 до 100)");
        }
        var unique = new HashSet<String>();
        long total = 0;
        for (var l : letters) {
            if (l == null || l.subject() == null || l.subject().isBlank() || l.subject().length() > 512
                    || l.subject().chars().anyMatch(Character::isISOControl) || l.plain() == null || l.html() == null
                    || l.plain().length() > 200000 || l.html().length() > 500000 || invalid(l.name(), 255)
                    || invalid(l.organization(), 512) || !validEmail(l.email())) {
                throw new IllegalArgumentException("Проверьте данные сформированного письма");
            }
            if (!unique.add(l.email().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Адрес получателя указан дважды: " + l.email());
            }
            total += l.subject().length() + l.plain().length() + l.html().length();
        }
        if (total > 4000000) {
            throw new IllegalArgumentException("Слишком большой объём текста рассылки. Уменьшите текст или число получателей.");
        }
    }

    private static boolean invalid(String raw, int limit) {
        return raw != null && (raw.length() > limit || raw.chars().anyMatch(Character::isISOControl));
    }

    private static boolean validEmail(String value) {
        if (value == null || value.isBlank() || invalid(value, 254) || !value.contains("@")) {
            return false;
        }
        try {
            var parsed = new InternetAddress(value, true);
            parsed.validate();
            return !parsed.isGroup() && parsed.getPersonal() == null && value.equals(parsed.getAddress());
        } catch (AddressException ex) {
            return false;
        }
    }

    public Batch get(UUID id) {
        return store.read(id);
    }

    public List<History> history() {
        return store.history();
    }

    public MailTransport.Attachment download(UUID id, int position) {
        store.head(id, false);
        return files.one(id, position);
    }

    public Batch start(UUID id, long revision, Collection<Integer> selected) {
        store.head(id, false);
        var settings = accounts.currentCredentials().settings();
        tx.executeWithoutResult(status -> store.start(id, revision, selected, settings));
        return get(id);
    }

    /**
     * At most one SMTP submission for this confirmation revision, including
     * concurrent requests.
     */
    public Batch next(UUID id, long revision) {
        var head = store.head(id, false);
        if (!"RUNNING".equals(head.state()) || head.revision() != revision) {
            return get(id);
        }
        MailAccountService.Credentials credentials;
        try {
            credentials = accounts.currentCredentials();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            tx.executeWithoutResult(status -> store.claim(id, revision, null, transport, ex.getMessage()));
            return get(id);
        }
        var attempt = tx.execute(status -> store.claim(id, revision, credentials.settings(), transport, null));
        if (attempt != null) {
            var submission = delivery.send(credentials, attempt.prepared(), marker -> Boolean.TRUE.equals(
                    tx.execute(status -> store.marker(id, attempt, marker))));
            if (submission != null) {
                boolean save = credentials.settings().saveSent();
                boolean copy = Boolean.TRUE.equals(tx.execute(status -> store.finish(id, attempt, submission.smtp(), save, delay)));
                if (copy) {
                    copy(id, attempt.position(), attempt.revision(), credentials, submission.markerError());
                }
            }
        }
        return get(id);
    }

    public Batch stop(UUID id) {
        tx.executeWithoutResult(status -> store.stop(id));
        return get(id);
    }

    public Batch retryCopy(UUID id, int position, long revision) {
        store.head(id, false);
        copy(id, position, revision, accounts.currentCredentials(), null);
        return get(id);
    }

    private void copy(UUID id, int position, long revision, MailAccountService.Credentials credentials, String markerError) {
        var copy = tx.execute(status -> store.claimCopy(id, position, revision, credentials.settings()));
        if (copy != null) {
            var result = delivery.copy(credentials, copy.prepared(), copy.marker(), markerError);
            tx.executeWithoutResult(status -> store.finishCopy(id, position, copy.revision(), result));
        }
    }
}
