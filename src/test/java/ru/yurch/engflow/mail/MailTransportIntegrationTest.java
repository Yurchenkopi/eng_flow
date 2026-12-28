package ru.yurch.engflow.mail;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

@ResourceLock("greenmail-tls")
class MailTransportIntegrationTest {

    private static final String FROM = "engineer@example.test";
    private static final String TO = "supplier@example.test";
    private static final String PASSWORD = "mail-fixture-password";
    private static final String SENT = "Исходящие EngFlow";
    private static final String STORE_PROPERTY = "greenmail.tls.keystore.file";
    private static final String STORE_PASSWORD = "greenmail.tls.keystore.password";
    private static final String KEY_PASSWORD = "greenmail.tls.key.password";

    @TempDir
    static Path temp;
    private static String oldStore;
    private static String oldStorePassword;
    private static String oldKeyPassword;
    private static SSLContext trusted;
    private static SSLContext serverContext;
    private GreenMail mail;
    private MailTransport transport;

    @BeforeAll
    static void trustOnlyLoopbackFixture() throws Exception {
        Path keyfile = temp.resolve("server.p12");
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost",
                "-ext", "SAN=DNS:localhost", "-validity", "2", "-keystore", keyfile.toString(), "-storetype", "PKCS12",
                "-storepass", "changeit", "-keypass", "changeit", "-noprompt").redirectErrorStream(true).start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(keyfile)) {
            keys.load(input, "changeit".toCharArray());
        }
        KeyStore certs = KeyStore.getInstance(KeyStore.getDefaultType());
        certs.load(null, null);
        certs.setCertificateEntry("localhost", keys.getCertificate("fixture"));
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(certs);
        trusted = SSLContext.getInstance("TLS");
        trusted.init(null, trust.getTrustManagers(), null);
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, "changeit".toCharArray());
        serverContext = SSLContext.getInstance("TLS");
        serverContext.init(managers.getKeyManagers(), null, null);
        oldStore = System.setProperty(STORE_PROPERTY, keyfile.toString());
        oldStorePassword = System.setProperty(STORE_PASSWORD, "changeit");
        oldKeyPassword = System.setProperty(KEY_PASSWORD, "changeit");
    }

    @AfterAll
    static void restoreTestProperties() {
        restore(STORE_PROPERTY, oldStore);
        restore(STORE_PASSWORD, oldStorePassword);
        restore(KEY_PASSWORD, oldKeyPassword);
    }

    private static void restore(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    @BeforeEach
    void startLoopbackServer() throws Exception {
        mail = new GreenMail(new ServerSetup[]{
                new ServerSetup(0, "127.0.0.1", "smtps"),
                new ServerSetup(0, "127.0.0.1", "imaps"),
                new ServerSetup(0, "127.0.0.1", "smtp").startTlsEnabled(true),
                new ServerSetup(0, "127.0.0.1", "imap").startTlsEnabled(true)});
        mail.setUser(FROM, FROM, PASSWORD);
        mail.setUser(TO, TO, "recipient-fixture");
        mail.start();
        transport = new MailTransport() {

            @Override
            Session session(String protocol, String mode) {
                Session session = super.session(protocol, mode);
                session.getProperties().put("mail." + protocol + ".ssl.socketFactory", trusted.getSocketFactory());
                return session;
            }

            @Override
            long[] copyWaits() {
                return new long[]{10, 30};
            }
        };
        try (Store store = openStore()) {
            assertTrue(store.getFolder(SENT).create(Folder.HOLDS_MESSAGES));
        }
    }

    @AfterEach
    void stopServer() {
        if (mail != null) {
            mail.stop();
        }
    }

    @Test
    void individualMimeAndSentCopyPreserveTheConfirmedContentAndAttachment() throws Exception {
        MailAccountService.Credentials account = account();
        transport.check(account);
        byte[] excel;
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            workbook.createSheet("Запрос").createRow(0).createCell(0).setCellValue("Втулка");
            workbook.write(bytes);
            excel = bytes.toByteArray();
        }
        String filename = "Перечень изделий.xlsx";
        var attachment = new MailTransport.Attachment(filename,
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", excel);
        String html = "<p>Добрый день, Ирина!</p><table><tr><td>Втулка</td><td>38</td></tr></table>";
        var envelope = new MailTransport.Envelope(TO, "Ирина", "Запрос № 3", "Добрый день, Ирина!\nВтулка: 38", html, attachment);
        var prepared = transport.prepare(account.settings(), envelope);
        assertNotEquals(prepared.messageId(), transport.prepare(account.settings(), envelope).messageId());
        assertEquals(MailTransport.SmtpStatus.SENT, transport.send(account, prepared).status());
        var delivered = mail.getReceivedMessages();
        assertEquals(1, delivered.length);
        MimeMessage actual = delivered[0];
        assertEquals(prepared.messageId(), actual.getMessageID());
        assertEquals("Запрос № 3", actual.getSubject());
        assertNotNull(actual.getSentDate());
        assertEquals("Павел", ((InternetAddress) actual.getFrom()[0]).getPersonal());
        assertEquals(FROM, ((InternetAddress) actual.getReplyTo()[0]).getAddress());
        assertEquals(1, actual.getAllRecipients().length);
        assertEquals(TO, ((InternetAddress) actual.getAllRecipients()[0]).getAddress());
        assertEquals("Ирина", ((InternetAddress) actual.getAllRecipients()[0]).getPersonal());
        Multipart mixed = (Multipart) actual.getContent();
        Multipart alternative = (Multipart) mixed.getBodyPart(0).getContent();
        assertTrue(alternative.getBodyPart(0).getContent().toString().contains("Втулка: 38"));
        assertEquals(html, alternative.getBodyPart(1).getContent());
        assertEquals(filename, mixed.getBodyPart(1).getFileName());
        assertArrayEquals(excel, mixed.getBodyPart(1).getInputStream().readAllBytes());
        assertEquals(MailTransport.CopyStatus.SAVED, transport.saveCopy(account, prepared).status());
        assertEquals(MailTransport.CopyStatus.SAVED, transport.saveCopy(account, prepared).status());
        try (Store store = openStore()) {
            Folder sent = store.getFolder(SENT);
            sent.open(Folder.READ_ONLY);
            assertEquals(1, sent.getMessageCount());
            MimeMessage copy = (MimeMessage) sent.getMessage(1);
            assertEquals(prepared.messageId(), copy.getMessageID());
            ByteArrayOutputStream actualCopy = new ByteArrayOutputStream();
            copy.writeTo(actualCopy);
            assertArrayEquals(prepared.mime(), actualCopy.toByteArray());
            sent.close(false);
        }
    }

    @Test
    void accountingBatchUsesOneMessageForAllRecipientsAndAllOriginalsIncludingEmptyBody() throws Exception {
        String second = "accounts@example.test";
        mail.setUser(second, second, "accountant-fixture");
        var credentials = account();
        var invoices = List.of(
                new MailTransport.Attachment("Счёт № 1.pdf", "application/pdf", new byte[]{37, 80, 68, 70, 49}),
                new MailTransport.Attachment("Счёт № 2.pdf", "application/pdf", new byte[]{37, 80, 68, 70, 50}));
        var prepared = transport.prepare(credentials.settings(), List.of(TO, second), "ИТ123 СЧЕТА", "", "", invoices);
        assertEquals(0, mail.getReceivedMessages().length);
        var marker = transport.captureSentMarker(credentials);
        assertNotNull(marker.marker(), marker.error());
        assertEquals(MailTransport.SmtpStatus.SENT, transport.send(credentials, prepared).status());
        var delivered = mail.getReceivedMessages();
        assertEquals(2, delivered.length);
        for (MimeMessage message : delivered) {
            assertEquals(prepared.messageId(), message.getMessageID());
            assertEquals("ИТ123 СЧЕТА", message.getSubject());
            assertEquals(2, message.getAllRecipients().length);
            assertEquals(TO, ((InternetAddress) message.getRecipients(Message.RecipientType.TO)[0]).getAddress());
            assertEquals(second, ((InternetAddress) message.getRecipients(Message.RecipientType.TO)[1]).getAddress());
            var mixed = (Multipart) message.getContent();
            assertEquals(3, mixed.getCount());
            var alternative = (Multipart) mixed.getBodyPart(0).getContent();
            assertTrue(alternative.getBodyPart(0).getContent().toString().isBlank());
            assertTrue(alternative.getBodyPart(1).getContent().toString().isBlank());
            for (int i = 0; i < invoices.size(); i++) {
                var part = mixed.getBodyPart(i + 1);
                assertEquals(invoices.get(i).filename(), part.getFileName());
                assertArrayEquals(invoices.get(i).data(), part.getInputStream().readAllBytes());
            }
        }
        assertEquals(MailTransport.CopyStatus.SAVED, transport.saveCopy(credentials, prepared, marker.marker()).status());
        assertEquals(MailTransport.CopyStatus.SAVED, transport.saveCopy(credentials, prepared, marker.marker()).status());
        try (Store store = openStore()) {
            Folder sent = store.getFolder(SENT);
            sent.open(Folder.READ_ONLY);
            assertEquals(1, sent.getMessageCount());
            ByteArrayOutputStream copy = new ByteArrayOutputStream();
            sent.getMessage(1).writeTo(copy);
            assertArrayEquals(prepared.mime(), copy.toByteArray());
            sent.close(false);
        }
    }

    @Test
    void rejectionOfOneBatchRecipientDoesNotSubmitToTheOther() throws Exception {
        try (LoopbackSmtp fixture = new LoopbackSmtp(serverContext.getServerSocketFactory(), n -> n == 2)) {
            var account = credentials("localhost", fixture.port(), "TLS", SENT, PASSWORD);
            var prepared = transport.prepare(account.settings(), List.of(TO, "accounts@example.test"), "Тест", "", "", List.of());
            assertEquals(MailTransport.SmtpStatus.ERROR, transport.send(account, prepared).status());
            assertEquals(0, fixture.bodies());
        }
    }

    @Test
    void batchRejectsEmptyOrRepeatedAddressesAndDoesNotAcceptNonToSnapshotRecipients() throws Exception {
        var account = account();
        var settings = account.settings();
        assertThrows(IllegalArgumentException.class, () -> transport.prepare(settings, List.of(), "Тест", "", "", List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> transport.prepare(settings, List.of(TO, TO.toUpperCase(Locale.ROOT)), "Тест", "", "", List.of()));
        var snapshot = transport.prepare(settings, List.of(TO), "Тест", "", "", List.of());
        for (String header : List.of("Cc", "Bcc")) {
            var message = MailMime.read(transport.session("smtp", "TLS"), snapshot, settings);
            message.setHeader(header, "other@example.test");
            ByteArrayOutputStream changed = new ByteArrayOutputStream();
            message.writeTo(changed);
            var invalid = new MailTransport.Prepared(snapshot.messageId(), changed.toByteArray());
            assertEquals(MailTransport.SmtpStatus.ERROR, transport.send(account, invalid).status());
        }
        assertEquals(0, mail.getReceivedMessages().length);
    }

    @Test
    void imapFailureCanBeRetriedWithoutAnotherMessageAtTheSupplier() throws Exception {
        var account = account();
        var prepared = simple(account);
        assertEquals(MailTransport.SmtpStatus.SENT, transport.send(account, prepared).status());
        var wrongFolder = credentials("localhost", mail.getSmtps().getPort(), "TLS", "missing", PASSWORD);
        assertEquals(MailTransport.CopyStatus.ERROR, transport.saveCopy(wrongFolder, prepared).status());
        assertEquals(MailTransport.CopyStatus.SAVED, transport.saveCopy(account, prepared).status());
        assertEquals(1, supplierInboxCount());
    }

    private int supplierInboxCount() throws Exception {
        try (Store store = transport.session("imap", "TLS").getStore("imap")) {
            store.connect("localhost", mail.getImaps().getPort(), TO, "recipient-fixture");
            Folder folder = store.getFolder("INBOX");
            folder.open(Folder.READ_ONLY);
            int count = folder.getMessageCount();
            folder.close(false);
            return count;
        }
    }

    @Test
    void rejectsUntrustedCertificateMismatchedHostAndIncorrectPasswordWithoutExposingSecrets() {
        var credentials = account();
        var prepared = simple(credentials);
        assertEquals(MailTransport.SmtpStatus.ERROR, new MailTransport().send(credentials, prepared).status());
        var mismatched = credentials("127.0.0.1", mail.getSmtps().getPort(), "TLS", SENT, PASSWORD);
        assertEquals(MailTransport.SmtpStatus.ERROR, transport.send(mismatched, prepared).status());
        var wrong = credentials("localhost", mail.getSmtps().getPort(), "TLS", SENT, "not-the-test-password");
        var result = transport.send(wrong, prepared);
        assertEquals(MailTransport.SmtpStatus.ERROR, result.status());
        assertFalse(result.error().contains(wrong.password()));
        var failure = assertThrows(IllegalArgumentException.class, () -> transport.check(wrong));
        assertFalse(failure.toString().contains(wrong.password()));
    }

    @Test
    void lostSmtpFinalReplyIsUnknownAndExplicitRejectionIsFailure() throws Exception {
        try (LoopbackSmtp fixture = new LoopbackSmtp(serverContext.getServerSocketFactory(), false)) {
            var account = credentials("localhost", fixture.port(), "TLS", SENT, PASSWORD);
            assertEquals(MailTransport.SmtpStatus.UNKNOWN, transport.send(account, simple(account)).status());
            assertEquals(1, fixture.bodies());
        }
        try (LoopbackSmtp fixture = new LoopbackSmtp(serverContext.getServerSocketFactory(), true)) {
            var account = credentials("localhost", fixture.port(), "TLS", SENT, PASSWORD);
            assertEquals(MailTransport.SmtpStatus.ERROR, transport.send(account, simple(account)).status());
            assertEquals(0, fixture.bodies());
        }
    }

    @Test
    void startTlsUpgradesBothServicesBeforeAuthentication() {
        var settings = new MailAccountService.Settings(1, "local", "Engineer", FROM, FROM, "localhost", mail.getSmtp().getPort(),
                "STARTTLS", "localhost", mail.getImap().getPort(), "STARTTLS", true, SENT);
        var account = new MailAccountService.Credentials(settings, PASSWORD);
        transport.check(account);
        var prepared = simple(account);
        assertEquals(MailTransport.SmtpStatus.SENT, transport.send(account, prepared).status());
        assertEquals(MailTransport.CopyStatus.SAVED, transport.saveCopy(account, prepared).status());
    }

    @Test
    void mandatoryStartTlsNeverAuthenticatesOnPlaintext() throws Exception {
        try (LoopbackSmtp fixture = new LoopbackSmtp(javax.net.ServerSocketFactory.getDefault(), false)) {
            var account = credentials("localhost", fixture.port(), "STARTTLS", SENT, PASSWORD);
            assertEquals(MailTransport.SmtpStatus.ERROR, transport.send(account, simple(account)).status());
            assertEquals(0, fixture.auths());
        }
    }

    @Test
    void distinguishesImapFromSuccessfulSmtpWithoutSendingAnything() throws Exception {
        int closedPort;
        try (var socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            closedPort = socket.getLocalPort();
        }
        var settings = new MailAccountService.Settings(1, "local", "Test", FROM, FROM, "localhost", mail.getSmtps().getPort(),
                "TLS", "localhost", closedPort, "TLS", true, SENT);
        var account = new MailAccountService.Credentials(settings, PASSWORD);
        var problem = assertThrows(IllegalArgumentException.class, () -> transport.check(account));
        assertTrue(problem.getMessage().contains("IMAP:"));
        assertTrue(problem.getMessage().contains("TCP"));
        assertTrue(problem.getMessage().contains(Integer.toString(closedPort)));
        assertFalse(problem.getMessage().contains(PASSWORD));
        assertEquals(0, mail.getReceivedMessages().length);
        var missing = credentials("localhost", mail.getSmtps().getPort(), "TLS", "absent", PASSWORD);
        var folder = assertThrows(IllegalArgumentException.class, () -> transport.check(missing));
        assertTrue(folder.getMessage().contains("IMAP подключён"));
    }

    @Test
    void diagnosticLabelsTheActualStageAndNeverPrintsRawExceptionDetails() {
        String secret = "sample-private-value";
        Throwable[] errors = {
                new java.net.UnknownHostException(secret),
                new java.net.SocketTimeoutException(secret),
                new java.net.ConnectException(secret),
                new javax.net.ssl.SSLHandshakeException(secret),
                new java.security.cert.CertificateException(secret),
                new jakarta.mail.AuthenticationFailedException(secret),
                new java.io.IOException(secret)
        };
        String[] expected = {"DNS", "время ожидания", "TCP", "TLS", "сертификат", "авторизация", "подключение"};
        for (int i = 0; i < errors.length; i++) {
            var nested = new jakarta.mail.MessagingException(secret, (Exception) errors[i]);
            String message = MailTransport.diagnostic(nested, "IMAP", 993);
            assertTrue(message.contains(expected[i]));
            assertFalse(message.contains(secret));
        }
    }

    @Test
    void slowImapSearchHasAnOverallDeadlineAndNeverAppendsAfterTimeout() throws Exception {
        try (SearchFixture fixture = new SearchFixture(true)) {
            MailTransport shortDeadline = withDeadline();
            var credentials = fixture.credentials();
            var prepared = simple(credentials);
            long start = System.nanoTime();
            var result = shortDeadline.saveCopy(credentials, prepared);
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertEquals(MailTransport.CopyStatus.ERROR, result.status());
            assertTrue(result.error().contains("время ожидания"), result.error());
            assertTrue(elapsedMillis < 5000, "Whole request deadline, actual ms: " + elapsedMillis);
            assertEquals(1, fixture.searches.get());
            assertTrue(fixture.searchClosed.await(5, TimeUnit.SECONDS), "Cancelled search must disconnect");
            assertEquals(0, fixture.appends.get());
        }
    }

    @Test
    void imapServerRejectingSearchCannotTriggerClientSideScanOrAppend() throws Exception {
        try (SearchFixture fixture = new SearchFixture(false)) {
            var credentials = fixture.credentials();
            var result = withDeadline().saveCopy(credentials, simple(credentials));
            assertEquals(MailTransport.CopyStatus.ERROR, result.status());
            assertTrue(fixture.searches.get() >= 1);
            assertTrue(result.error().contains("поиск копии"), result.error());
            assertEquals(0, fixture.fetches.get());
            assertEquals(0, fixture.appends.get());
        }
    }

    @Test
    void yandexDateFallbackUsesBatchFetchAndPreservesExactlyOneCopy() throws Exception {
        try (SearchFixture fixture = new SearchFixture(SearchMode.DATE)) {
            var credentials = fixture.credentials("yandex");
            var prepared = simple(credentials);
            fixture.expectedId = prepared.messageId();
            var compatible = compatibleTransport();
            var first = compatible.saveCopy(credentials, prepared);
            assertEquals(MailTransport.CopyStatus.SAVED, first.status(), first.error());
            assertEquals(1, fixture.appends.get());
            var second = compatible.saveCopy(credentials, prepared);
            assertEquals(MailTransport.CopyStatus.SAVED, second.status(), second.error());
            assertEquals(1, fixture.appends.get());
            assertTrue(fixture.fetches.get() >= 1);
            assertEquals(0, fixture.unboundedFetches.get());
        }
    }

    @Test
    void ordinarySequenceHeaderSearchWorksWhenUidHeaderSearchIsRejected() throws Exception {
        try (SearchFixture fixture = new SearchFixture(SearchMode.HEADER)) {
            var credentials = fixture.credentials();
            var prepared = simple(credentials);
            fixture.expectedId = prepared.messageId();
            fixture.existing = true;
            var result = compatibleTransport().saveCopy(credentials, prepared);
            assertEquals(MailTransport.CopyStatus.SAVED, result.status(), result.error());
            assertEquals(0, fixture.appends.get());
            assertEquals(1, fixture.fetches.get());
        }
    }

    @Test
    void incompleteDateFetchCannotProveAbsenceAndDoesNotAppend() throws Exception {
        try (SearchFixture fixture = new SearchFixture(SearchMode.PARTIAL_DATE)) {
            var credentials = fixture.credentials("yandex");
            var result = compatibleTransport().saveCopy(credentials, simple(credentials));
            assertEquals(MailTransport.CopyStatus.ERROR, result.status());
            assertTrue(result.error().contains("FETCH-RESULT"), result.error());
            assertEquals(0, fixture.appends.get());
        }
    }

    @Test
    void freshMarkerAvoidsSearchAndOldFolderScanAndRetryDoesNotDuplicate() throws Exception {
        try (SearchFixture fixture = new SearchFixture(SearchMode.MARKER)) {
            var credentials = markerCredentials(fixture);
            var engine = compatibleTransport();
            var prepared = simple(credentials);
            fixture.expectedId = prepared.messageId();
            var capture = engine.captureSentMarker(credentials);
            assertNotNull(capture.marker(), capture.error());
            assertEquals(10001, capture.marker().nextUid());
            assertEquals(MailTransport.SmtpStatus.SENT, engine.send(credentials, prepared).status());
            var copy = engine.saveCopy(credentials, prepared, capture.marker());
            assertEquals(MailTransport.CopyStatus.SAVED, copy.status(), copy.error());
            assertEquals(0, fixture.searches.get());
            assertEquals(0, fixture.fetches.get());
            assertEquals(1, fixture.appends.get());

            var retry = engine.saveCopy(credentials, prepared, capture.marker());
            assertEquals(MailTransport.CopyStatus.SAVED, retry.status(), retry.error());
            assertEquals(1, fixture.appends.get());
            assertEquals(0, fixture.searches.get());
            assertEquals(1, fixture.fetches.get());
            assertEquals(0, fixture.unboundedFetches.get());
            assertEquals(1, supplierInboxCount());
        }
    }

    @Test
    void markerFetchIgnoresConcurrentUnrelatedMailAndFindsExistingCopy() throws Exception {
        try (SearchFixture fixture = new SearchFixture(SearchMode.MARKER)) {
            var credentials = markerCredentials(fixture);
            var engine = compatibleTransport();
            var prepared = simple(credentials);
            fixture.expectedId = prepared.messageId();
            var capture = engine.captureSentMarker(credentials);
            assertNotNull(capture.marker(), capture.error());
            fixture.addNew("<unrelated-new@example.test>");
            fixture.addNew(prepared.messageId());
            fixture.addNew("<another-new@example.test>");
            var copy = engine.saveCopy(credentials, prepared, capture.marker());
            assertEquals(MailTransport.CopyStatus.SAVED, copy.status(), copy.error());
            assertEquals(0, fixture.searches.get());
            assertEquals(1, fixture.fetches.get());
            assertEquals(0, fixture.appends.get());
            assertEquals(0, fixture.unboundedFetches.get());
        }
    }

    @Test
    void markerValidityChangeDoesNotBlindlyAppend() throws Exception {
        try (SearchFixture fixture = new SearchFixture(SearchMode.MARKER)) {
            var credentials = markerCredentials(fixture);
            var engine = compatibleTransport();
            var prepared = simple(credentials);
            var capture = engine.captureSentMarker(credentials);
            assertNotNull(capture.marker(), capture.error());
            fixture.validity.incrementAndGet();
            var copy = engine.saveCopy(credentials, prepared, capture.marker());
            assertEquals(MailTransport.CopyStatus.ERROR, copy.status());
            assertTrue(fixture.searches.get() > 0);
            assertEquals(0, fixture.appends.get());
        }
    }

    private MailAccountService.Credentials markerCredentials(SearchFixture fixture) {
        return new MailAccountService.Credentials(new MailAccountService.Settings(1, "yandex", "Test", FROM, FROM, "localhost",
                mail.getSmtps().getPort(), "TLS", "localhost", fixture.server.getLocalPort(), "TLS", true, "Sent"), PASSWORD);
    }

    private MailTransport compatibleTransport() {
        return new MailTransport() {

            @Override
            Session session(String protocol, String mode) {
                return transport.session(protocol, mode);
            }

            @Override
            long[] copyWaits() {
                return new long[]{10};
            }
        };
    }

    private MailTransport withDeadline() {
        return new MailTransport() {

            @Override
            Session session(String protocol, String mode) {
                return transport.session(protocol, mode);
            }

            @Override
            long copyTimeoutMillis() {
                return 2800;
            }
        };
    }

    private enum SearchMode {
        HANG, REJECT, DATE, HEADER, PARTIAL_DATE, MARKER
    }

    private static final class SearchFixture implements AutoCloseable {

        private final ServerSocket server;
        private final SearchMode mode;
        private volatile String expectedId = "<fixture@example.test>";
        private volatile boolean existing;
        private final AtomicInteger unboundedFetches = new AtomicInteger();
        private final AtomicInteger searches = new AtomicInteger();
        private final AtomicInteger fetches = new AtomicInteger();
        private final AtomicInteger appends = new AtomicInteger();
        private final AtomicInteger nextUid = new AtomicInteger(10001);
        private final AtomicInteger validity = new AtomicInteger(1);
        private final java.util.Map<Integer, String> recentIds = new java.util.concurrent.ConcurrentHashMap<>();
        private final CountDownLatch searchClosed = new CountDownLatch(1);
        private final java.util.Set<Socket> clients = java.util.concurrent.ConcurrentHashMap.newKeySet();

        SearchFixture(boolean hang) throws IOException {
            this(hang ? SearchMode.HANG : SearchMode.REJECT);
        }

        SearchFixture(SearchMode mode) throws IOException {
            this.mode = mode;
            server = serverContext.getServerSocketFactory().createServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"));
            Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try {
                        Socket client = server.accept();
                        clients.add(client);
                        Thread.ofVirtual().start(() -> serve(client));
                    } catch (IOException ignored) {
                        return;
                    }
                }
            });
        }

        MailAccountService.Credentials credentials() {
            return credentials("local");
        }

        MailAccountService.Credentials credentials(String provider) {
            return new MailAccountService.Credentials(new MailAccountService.Settings(1, provider, "Test", FROM, FROM, "localhost", 465,
                    "TLS", "localhost", server.getLocalPort(), "TLS", true, "Sent"), PASSWORD);
        }

        private void addNew(String id) {
            recentIds.put(nextUid.getAndIncrement(), id);
        }

        private void markerFetch(String args, PrintWriter output) {
            if (args.contains("*") || !args.contains("BODY.PEEK[HEADER.FIELDS (MESSAGE-ID)]")) {
                unboundedFetches.incrementAndGet();
                return;
            }
            String[] bounds = args.split(" ")[1].split(":");
            int first = Integer.parseInt(bounds[0]);
            int last = Integer.parseInt(bounds[1]);
            if (first < 10001 || last < first || last >= nextUid.get()) {
                unboundedFetches.incrementAndGet();
                return;
            }
            for (int uid = first; uid <= last; uid++) {
                String id = recentIds.get(uid);
                if (id == null) {
                    continue;
                }
                String header = "Message-ID: " + id + "\r\n\r\n";
                output.print("* " + uid + " FETCH (UID " + uid + " BODY[HEADER.FIELDS (MESSAGE-ID)] {"
                        + header.length() + "}\r\n" + header + ")\r\n");
            }
        }

        private void serve(Socket client) {
            boolean searching = false;
            try (client;
                    BufferedReader input = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                    PrintWriter output = new PrintWriter(client.getOutputStream(), true, StandardCharsets.US_ASCII)) {
                output.print("* OK Local IMAP fixture ready\r\n");
                output.flush();
                for (String line = input.readLine(); line != null; line = input.readLine()) {
                    String[] parts = line.split(" ", 3);
                    String tag = parts[0];
                    String command = parts[1].toUpperCase(Locale.ROOT);
                    switch (command) {
                        case "CAPABILITY" :
                            output.print("* CAPABILITY IMAP4rev1\r\n");
                            break;
                        case "LIST" :
                            output.print("* LIST () \"/\" \"Sent\"\r\n");
                            break;
                        case "STATUS" :
                            output.print("* STATUS \"Sent\" (UIDVALIDITY " + validity.get() + " UIDNEXT " + nextUid.get() + ")\r\n");
                            break;
                        case "SELECT" :
                        case "EXAMINE" :
                            output.print("* FLAGS (\\Seen)\r\n* " + (nextUid.get() - 1) + " EXISTS\r\n* 0 RECENT\r\n");
                            output.print("* OK [UIDVALIDITY " + validity.get() + "] UIDs valid\r\n* OK [UIDNEXT "
                                    + nextUid.get() + "] next UID\r\n");
                            break;
                        case "UID" :
                        case "SEARCH" :
                            if (command.equals("SEARCH") || parts[2].startsWith("SEARCH ")) {
                                searching = true;
                                searches.incrementAndGet();
                                if (mode == SearchMode.HANG) {
                                    while (!output.checkError()) {
                                        output.print("* 10000 EXISTS\r\n");
                                        output.flush();
                                        Thread.sleep(100);
                                    }
                                    return;
                                }
                                boolean accepted = command.equals("SEARCH")
                                        && (((mode == SearchMode.DATE || mode == SearchMode.PARTIAL_DATE) && parts[2].startsWith("SINCE "))
                                                || (mode == SearchMode.HEADER && parts[2].startsWith("HEADER ")));
                                if (accepted) {
                                    output.print(existing ? "* SEARCH 1 2 3\r\n" : "* SEARCH 1 2\r\n");
                                    break;
                                }
                                output.print(tag + " NO Search temporarily unavailable\r\n");
                                output.flush();
                                continue;
                            }
                            fetches.incrementAndGet();
                            if (mode == SearchMode.MARKER) {
                                markerFetch(parts[2], output);
                            }
                            break;
                        case "FETCH" :
                            fetches.incrementAndGet();
                            if (parts[2].contains("*") || !parts[2].contains("BODY.PEEK[HEADER.FIELDS (MESSAGE-ID)]")) {
                                unboundedFetches.incrementAndGet();
                            }
                            for (int seq = 1; seq <= (mode == SearchMode.PARTIAL_DATE ? 1 : existing ? 3 : 2); seq++) {
                                String id = seq == 3 ? expectedId : "<unrelated" + seq + "@example.test>";
                                String header = "Message-ID: " + id + "\r\n\r\n";
                                output.print("* " + seq + " FETCH (UID " + (100 + seq) + " BODY[HEADER.FIELDS (MESSAGE-ID)] {"
                                        + header.length() + "}\r\n" + header + ")\r\n");
                            }
                            break;
                        case "APPEND" :
                            appends.incrementAndGet();
                            var match = java.util.regex.Pattern.compile("\\{(\\d+)\\+?\\}$").matcher(line);
                            if (!match.find()) {
                                output.print(tag + " BAD missing literal\r\n");
                                output.flush();
                                continue;
                            }
                            output.print("+ send literal\r\n");
                            output.flush();
                            int remaining = Integer.parseInt(match.group(1));
                            while (remaining > 0) {
                                if (input.read() < 0) {
                                    return;
                                }
                                remaining--;
                            }
                            input.readLine();
                            existing = true;
                            if (mode == SearchMode.MARKER) {
                                addNew(expectedId);
                            }
                            break;
                        case "LOGOUT" :
                            output.print("* BYE\r\n" + tag + " OK LOGOUT completed\r\n");
                            output.flush();
                            return;
                        default :
                            break;
                    }
                    output.print(tag + " OK completed\r\n");
                    output.flush();
                }
            } catch (IOException ignored) {
                // A cancelled read closes the socket; no message data is sent.
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                clients.remove(client);
                if (searching) {
                    searchClosed.countDown();
                }
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
            for (Socket client : clients) {
                client.close();
            }
        }
    }

    private MailTransport.Prepared simple(MailAccountService.Credentials account) {
        return transport.prepare(account.settings(), new MailTransport.Envelope(TO, "Ирина", "Тема", "Текст", "<p>Текст</p>", null));
    }

    private Store openStore() throws Exception {
        Store store = transport.session("imap", "TLS").getStore("imap");
        store.connect("localhost", mail.getImaps().getPort(), FROM, PASSWORD);
        return store;
    }

    private MailAccountService.Credentials account() {
        return credentials("localhost", mail.getSmtps().getPort(), "TLS", SENT, PASSWORD);
    }

    private MailAccountService.Credentials credentials(String host, int port, String mode, String sent, String password) {
        return new MailAccountService.Credentials(new MailAccountService.Settings(1, "local", "Павел", FROM, FROM, host, port, mode,
                "localhost", mail.getImaps().getPort(), "TLS", true, sent), password);
    }
}
