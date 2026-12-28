package ru.yurch.engflow.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailAccountService.Credentials;
import ru.yurch.engflow.mail.MailAccountService.Settings;
import ru.yurch.engflow.mail.OutgoingDelivery;
import ru.yurch.engflow.mail.MailTransport.SmtpStatus;
import ru.yurch.engflow.security.CurrentUserService;

/**
 * Network I/O is deliberately outside database transactions. A committed claim
 * precedes every SMTP/IMAP operation.
 */
@Service
public class RfqMailService {

    private final RfqService rfq;
    private final MailAccountService accounts;
    private final OutgoingDelivery delivery;
    private final CurrentUserService users;

    public RfqMailService(RfqService rfq, MailAccountService accounts, OutgoingDelivery delivery, CurrentUserService users) {
        this.rfq = rfq;
        this.accounts = accounts;
        this.delivery = delivery;
        this.users = users;
    }

    public static String senderToken(Settings settings) {
        try {
            var value = settings.userId() + "\n" + settings.email() + "\n" + settings.senderName();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private RfqService.Draft ownDraft(long id) {
        var draft = rfq.draft(id);
        if (draft.head().authorId() != users.require().id()) {
            throw new AccessDeniedException("Для отправки сформируйте собственный запрос");
        }
        return draft;
    }

    public void send(long id, Set<Long> selected, Map<Long, Long> versions, String sender) {
        var draft = ownDraft(id);
        if (selected == null || selected.isEmpty() || !draft.letters().stream().map(RfqService.Letter::id).toList().containsAll(selected)
                || !versions.keySet().containsAll(selected)) {
            throw new IllegalArgumentException("Выберите письма этого запроса и обновите предпросмотр");
        }
        Credentials credentials = accounts.currentCredentials();
        Settings settings = credentials.settings();
        if (!senderToken(settings).equals(sender)) {
            throw new IllegalArgumentException("Отправитель изменился. Обновите предпросмотр");
        }
        for (var letter : draft.letters()) {
            if (!selected.contains(letter.id())) {
                continue;
            }
            // Stale confirmations, parallel clicks and previously sent letters cannot
            // acquire the claim.
            var attempt = rfq.claimMail(id, letter.id(), versions.get(letter.id()), settings);
            if (attempt == null) {
                continue;
            }
            var result = delivery.send(credentials, attempt.prepared(),
                    marker -> rfq.recordCopyMarker(id, letter.id(), attempt.revision(), marker));
            if (result != null && rfq.finishMail(id, letter.id(), attempt.revision(), result.smtp(), settings.saveSent())
                    && result.smtp().status() == SmtpStatus.SENT && settings.saveSent()) {
                copy(id, letter.id(), attempt.revision(), credentials, result.markerError());
            }
        }
    }

    public void retryCopy(long id, long letterId, long revision) {
        ownDraft(id);
        copy(id, letterId, revision, accounts.currentCredentials(), null);
    }

    private void copy(long id, long letterId, long revision, Credentials credentials, String markerError) {
        var attempt = rfq.claimCopy(id, letterId, revision, credentials.settings());
        if (attempt == null) {
            return;
        }
        var result = delivery.copy(credentials, attempt.prepared(), attempt.marker(), markerError);
        rfq.finishCopy(id, letterId, attempt.revision(), result);
    }
}
