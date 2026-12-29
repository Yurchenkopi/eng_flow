package ru.yurch.engflow.mail;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLException;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.Transport;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPTransport;
import org.springframework.stereotype.Service;

@Service
public class MailTransport {

    public record Attachment(String filename, String contentType, byte[] data, String contentId) {

        public Attachment(String filename, String contentType, byte[] data) {
            this(filename, contentType, data, null);
        }

        public Attachment {
            data = Objects.requireNonNull(data).clone();
        }

        @Override
        public byte[] data() {
            return data.clone();
        }
    }

    public record Envelope(String to, String recipientName, String subject, String plain, String html, Attachment attachment) {
    }

    public record Prepared(String messageId, byte[] mime) {

        public Prepared {
            Objects.requireNonNull(messageId);
            mime = Objects.requireNonNull(mime).clone();
        }

        @Override
        public byte[] mime() {
            return mime.clone();
        }
    }

    public enum SmtpStatus {
        SENT, ERROR, UNKNOWN
    }

    public record SmtpResult(SmtpStatus status, String error) {
    }

    public enum CopyStatus {
        SAVED, ERROR
    }

    public record CopyResult(CopyStatus status, String error) {
    }

    public record CopyMarker(String folder, long uidValidity, long nextUid, String mailboxToken) {

        public CopyMarker {
            Objects.requireNonNull(folder);
            Objects.requireNonNull(mailboxToken);
            if (folder.isBlank() || folder.length() > 255 || "INBOX".equalsIgnoreCase(folder)
                    || uidValidity < 1 || uidValidity > 4294967295L || nextUid < 1 || nextUid > 4294967295L
                    || !mailboxToken.matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("Некорректный маркер папки отправленных.");
            }
        }
    }

    public record MarkerResult(CopyMarker marker, String error) {
    }

    static String mailboxToken(MailAccountService.Settings settings) {
        try {
            String identity = settings.provider().toLowerCase(Locale.ROOT) + "\n" + settings.userId() + "\n"
                    + settings.email().toLowerCase(Locale.ROOT) + "\n" + settings.username() + "\n"
                    + settings.imapHost().toLowerCase(Locale.ROOT) + "\n" + settings.imapPort() + "\n" + settings.imapSecurity();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    public MarkerResult captureSentMarker(MailAccountService.Credentials credentials) {
        ImapCopyGuard guard = new ImapCopyGuard();
        ImapProgress progress = new ImapProgress();
        AtomicReference<CopyMarker> captured = new AtomicReference<>();
        FutureTask<MarkerResult> operation = new FutureTask<>(() -> captureMarker(credentials, guard, progress, captured));
        Thread.ofVirtual().name("engflow-imap-marker").start(operation);
        try {
            return operation.get(8000, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            abortCopy(guard, operation);
            CopyMarker marker = captured.get();
            return marker == null
                    ? new MarkerResult(null, "IMAP: не получен маркер папки до отправки." + progress.detail())
                    : new MarkerResult(marker, null);
        } catch (InterruptedException ex) {
            abortCopy(guard, operation);
            Thread.currentThread().interrupt();
            return new MarkerResult(null, "IMAP: получение маркера прервано." + progress.detail());
        } catch (ExecutionException ex) {
            return new MarkerResult(null, "IMAP: не удалось получить маркер папки." + progress.detail());
        }
    }

    private MarkerResult captureMarker(
            MailAccountService.Credentials credentials,
            ImapCopyGuard guard,
            ImapProgress progress,
            AtomicReference<CopyMarker> captured) {
        var settings = credentials.settings();
        Store store = null;
        try {
            SentCopies.ensureActive(guard::expired);
            progress.phase("подключение и авторизация");
            Session session = session("imap", settings.imapSecurity());
            guard.configure(session);
            store = session.getStore("imap");
            store.connect(settings.imapHost(), settings.imapPort(), settings.username(), credentials.password());
            SentCopies.Cursor cursor = SentCopies.capture(store, settings.sentFolder(), progress, guard::expired);
            CopyMarker marker = new CopyMarker(cursor.folder(), cursor.validity(), cursor.next(), mailboxToken(settings));
            captured.set(marker);
            return new MarkerResult(marker, null);
        } catch (SentCopies.NoSentFolder ex) {
            return new MarkerResult(null, "IMAP: не найдена папка отправленных." + progress.detail());
        } catch (MessagingException | IllegalArgumentException ex) {
            return new MarkerResult(null, "IMAP: не получен маркер папки до отправки." + progress.detail());
        } finally {
            progress.phase("закрытие соединения");
            close(store);
            guard.closeSockets();
        }
    }

    public Prepared prepare(MailAccountService.Settings settings, Envelope envelope) {
        List<Attachment> attachments = envelope.attachment() == null ? List.of() : List.of(envelope.attachment());
        return MailMime.prepare(settings, Collections.singletonList(envelope.to()), envelope.recipientName(),
                envelope.subject(), envelope.plain(), envelope.html(), attachments);
    }

    public Prepared prepare(
            MailAccountService.Settings settings,
            List<String> to,
            String subject,
            String plain,
            String html,
            List<Attachment> attachments) {
        return MailMime.prepare(settings, to, null, subject, plain, html, attachments);
    }

    /**
     * Individual messages use canonical attachment encoding so an immutable copy
     * needs no duplicate file payloads.
     */
    public Prepared prepareIndividual(
            MailAccountService.Settings settings,
            String to,
            String recipientName,
            String subject,
            String plain,
            String html,
            List<Attachment> attachments) {
        return MailMime.prepare(settings, List.of(to), recipientName, subject, plain, html, attachments, true);
    }

    public SmtpResult send(MailAccountService.Credentials credentials, Prepared prepared) {
        MailAccountService.Settings settings = credentials.settings();
        Transport transport = null;
        boolean submitting = false;
        try {
            Session session = session("smtp", settings.smtpSecurity());
            MimeMessage message = MailMime.read(session, prepared, settings);
            transport = session.getTransport("smtp");
            transport.connect(settings.smtpHost(), settings.smtpPort(), settings.username(), credentials.password());
            requireAuthentication(transport);
            submitting = true;
            transport.sendMessage(message, message.getAllRecipients());
            return new SmtpResult(SmtpStatus.SENT, null);
        } catch (MessagingException | IllegalArgumentException ex) {
            if (!submitting) {
                return new SmtpResult(SmtpStatus.ERROR, diagnostic(ex, "SMTP", settings.smtpPort()));
            }
            if (explicitRejection(ex)) {
                return new SmtpResult(SmtpStatus.ERROR, "SMTP-сервер отклонил письмо. Проверьте адрес и настройки.");
            }
            return new SmtpResult(SmtpStatus.UNKNOWN, "Ответ SMTP-сервера не подтверждён. Перед повтором проверьте отправку.");
        } finally {
            close(transport);
        }
    }

    public CopyResult saveCopy(MailAccountService.Credentials credentials, Prepared prepared) {
        return saveCopy(credentials, prepared, null);
    }

    public CopyResult saveCopy(MailAccountService.Credentials credentials, Prepared prepared, CopyMarker marker) {
        ImapCopyGuard guard = new ImapCopyGuard();
        ImapProgress progress = new ImapProgress();
        if (marker != null && !mailboxToken(credentials.settings()).equals(marker.mailboxToken())) {
            return new CopyResult(CopyStatus.ERROR, "Подключите исходные настройки IMAP для восстановления копии.");
        }
        FutureTask<CopyResult> operation = new FutureTask<>(() -> saveCopyWithinDeadline(credentials, prepared, marker, guard, progress));
        // Java 21 virtual-thread socket I/O is interruptible. The overall deadline is
        // independent of the per-read/write/connect timeouts in Jakarta Mail.
        Thread.ofVirtual().name("engflow-imap-copy").start(operation);
        try {
            return operation.get(copyTimeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            abortCopy(guard, operation);
            return progress.confirmed() ? new CopyResult(CopyStatus.SAVED, null) : unconfirmedCopy(progress);
        } catch (InterruptedException ex) {
            abortCopy(guard, operation);
            Thread.currentThread().interrupt();
            return progress.confirmed() ? new CopyResult(CopyStatus.SAVED, null) : unconfirmedCopy(progress);
        } catch (ExecutionException ex) {
            return new CopyResult(CopyStatus.ERROR, "IMAP: не удалось подтвердить сохранение копии." + progress.detail());
        }
    }

    private static void abortCopy(ImapCopyGuard guard, FutureTask<?> operation) {
        guard.expire();
        // Socket close/interrupt can briefly contend with TLS/IMAP library
        // monitors. Let the HTTP request return at its deadline.
        Thread.ofPlatform().daemon().name("engflow-imap-cancel").start(() -> {
            guard.closeSockets();
            operation.cancel(true);
        });
    }

    private CopyResult unconfirmedCopy(ImapProgress progress) {
        return new CopyResult(CopyStatus.ERROR,
                "IMAP: время ожидания копии истекло. Письмо могло сохраниться позже. Проверьте папку перед повтором только сохранения."
                        + progress.detail());
    }

    long copyTimeoutMillis() {
        return 30000;
    }

    private CopyResult saveCopyWithinDeadline(
            MailAccountService.Credentials credentials,
            Prepared prepared,
            CopyMarker marker,
            ImapCopyGuard guard,
            ImapProgress progress) {
        MailAccountService.Settings settings = credentials.settings();
        Store store = null;
        boolean connected = false;
        try {
            SentCopies.ensureActive(guard::expired);
            progress.phase("подключение и авторизация");
            Session session = session("imap", settings.imapSecurity());
            guard.configure(session);
            MimeMessage message = MailMime.read(session, prepared, settings);
            store = session.getStore("imap");
            store.connect(settings.imapHost(), settings.imapPort(), settings.username(), credentials.password());
            connected = true;
            if (marker != null) {
                try {
                    SentCopies.saveFresh(store, marker, message, copyWaits(), guard::expired, progress);
                    return new CopyResult(CopyStatus.SAVED, null);
                } catch (SentCopies.MarkerUnavailable ex) {
                    // A recreated folder or a very old cursor no longer proves
                    // absence. Only the bounded exact legacy lookup may proceed.
                    SentCopies.ensureActive(guard::expired);
                    progress.phase("резервный поиск после изменения UID");
                    SentCopies.save(store, marker.folder(), message, copyWaits(), guard::expired,
                            "yandex".equalsIgnoreCase(settings.provider()), progress);
                    return new CopyResult(CopyStatus.SAVED, null);
                }
            }
            progress.phase("резервный поиск копии");
            SentCopies.save(store, settings.sentFolder(), message, copyWaits(), guard::expired,
                    "yandex".equalsIgnoreCase(settings.provider()), progress);
            return new CopyResult(CopyStatus.SAVED, null);
        } catch (SentCopies.UnconfirmedSearch ex) {
            return new CopyResult(CopyStatus.ERROR,
                    "IMAP: поиск копии не подтверждён сервером. Добавление отменено во избежание дубликатов. Код: " + ex.getMessage()
                            + "." + progress.detail());
        } catch (SentCopies.NoSentFolder ex) {
            return new CopyResult(CopyStatus.ERROR, "Папка отправленных не найдена. Укажите её в настройках аккаунта." + progress.detail());
        } catch (MessagingException | IllegalArgumentException ex) {
            String details = connected
                    ? "IMAP: вход в ящик выполнен, но сохранить копию не удалось. Проверьте папку отправленных и повторите сохранение."
                    : diagnostic(ex, "IMAP", settings.imapPort());
            return new CopyResult(CopyStatus.ERROR, details + progress.detail());
        } finally {
            progress.phase("закрытие соединения");
            close(store);
            guard.closeSockets();
        }
    }

    public void check(MailAccountService.Credentials credentials) {
        MailAccountService.Settings settings = credentials.settings();
        Transport transport = null;
        try {
            transport = session("smtp", settings.smtpSecurity()).getTransport("smtp");
            transport.connect(settings.smtpHost(), settings.smtpPort(), settings.username(), credentials.password());
            requireAuthentication(transport);
        } catch (MessagingException | IllegalArgumentException ex) {
            throw new IllegalArgumentException(diagnostic(ex, "SMTP", settings.smtpPort()));
        } finally {
            close(transport);
        }
        if (settings.saveSent()) {
            checkImap(credentials);
        }
    }

    private void checkImap(MailAccountService.Credentials credentials) {
        MailAccountService.Settings settings = credentials.settings();
        Store store = null;
        boolean connected = false;
        try {
            store = session("imap", settings.imapSecurity()).getStore("imap");
            store.connect(settings.imapHost(), settings.imapPort(), settings.username(), credentials.password());
            connected = true;
            SentCopies.folder(store, settings.sentFolder());
        } catch (SentCopies.NoSentFolder ex) {
            throw new IllegalArgumentException("IMAP подключён. Укажите существующую папку отправленных писем.");
        } catch (MessagingException | IllegalArgumentException ex) {
            throw new IllegalArgumentException(connected
                    ? "IMAP: вход в ящик выполнен, но проверить папку отправленных не удалось. Проверьте её название и доступ."
                    : diagnostic(ex, "IMAP", settings.imapPort()));
        } finally {
            close(store);
        }
    }

    Session session(String protocol, String mode) {
        if (!"TLS".equals(mode) && !"STARTTLS".equals(mode)) {
            throw new IllegalArgumentException("Выберите TLS или STARTTLS.");
        }
        Properties properties = new Properties();
        String prefix = "mail." + protocol + ".";
        properties.setProperty(prefix + "connectiontimeout", "5000");
        properties.setProperty(prefix + "timeout", "8000");
        properties.setProperty(prefix + "writetimeout", "8000");
        properties.setProperty(prefix + "ssl.enable", String.valueOf("TLS".equals(mode)));
        properties.setProperty(prefix + "ssl.checkserveridentity", "true");
        properties.setProperty(prefix + "ssl.protocols", "TLSv1.3 TLSv1.2");
        properties.setProperty(prefix + "starttls.enable", String.valueOf("STARTTLS".equals(mode)));
        properties.setProperty(prefix + "starttls.required", String.valueOf("STARTTLS".equals(mode)));
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.quitwait", "false");
        properties.setProperty("mail.smtp.allow8bitmime", "false");
        properties.setProperty("mail.smtp.sendpartial", "false");
        properties.setProperty("mail.imap.peek", "true");
        properties.setProperty("mail.imap.usesocketchannels", "true");
        properties.setProperty("mail.imap.throwsearchexception", "true");
        properties.setProperty("mail.debug", "false");
        properties.setProperty("mail.debug.auth", "false");
        return Session.getInstance(properties);
    }

    long[] copyWaits() {
        return new long[]{3200};
    }

    private static void requireAuthentication(Transport transport) throws MessagingException {
        if (!(transport instanceof SMTPTransport smtp) || !smtp.isSSL() || !smtp.supportsExtension("AUTH")) {
            throw new AuthenticationFailedException("Требуется защищённая авторизация.");
        }
    }

    private static boolean explicitRejection(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SMTPSendFailedException command && rejected(command.getReturnCode())) {
                return true;
            }
            if (cause instanceof SMTPAddressFailedException recipient && rejected(recipient.getReturnCode())) {
                return true;
            }
        }
        return false;
    }

    private static boolean rejected(int code) {
        return code >= 400 && code < 600;
    }

    // Never return exception messages: protocol replies and nested causes can
    // contain account data.
    static String diagnostic(Throwable error, String protocol, int port) {
        if (hasCause(error, CertificateException.class)) {
            return protocol + ": сертификат сервера не прошёл проверку. Проверьте имя сервера, дату и доверенные сертификаты Java.";
        }
        if (hasCause(error, SSLException.class)) {
            return protocol + ": не удалось установить защищённое соединение TLS. Проверьте адрес, порт и тип соединения.";
        }
        if (hasCause(error, UnknownHostException.class)) {
            return protocol + ": DNS не смог определить адрес почтового сервера. Проверьте имя сервера и подключение к сети.";
        }
        if (hasCause(error, SocketTimeoutException.class)) {
            return protocol + ": истекло время ожидания ответа сервера (порт " + port + "). Проверьте доступность порта из этой сети.";
        }
        if (hasCause(error, ConnectException.class) || hasCause(error, NoRouteToHostException.class)) {
            return protocol + ": не удалось установить TCP-соединение с портом " + port + ". Проверьте сеть и доступность сервера.";
        }
        if (hasCause(error, AuthenticationFailedException.class)) {
            return protocol + ": авторизация не удалась. Проверьте логин, пароль приложения и доступ почтовых клиентов.";
        }
        return protocol + ": не удалось завершить подключение. Проверьте настройки сервера и разрешения почтового клиента.";
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 16; depth++) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static void close(jakarta.mail.Service service) {
        if (service != null) {
            try {
                service.close();
            } catch (MessagingException ignored) {
                // QUIT/LOGOUT failure must not overturn an already acknowledged submission or
                // APPEND.
            }
        }
    }
}
