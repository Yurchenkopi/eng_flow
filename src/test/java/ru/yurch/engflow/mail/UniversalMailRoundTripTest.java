package ru.yurch.engflow.mail;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import com.icegreen.greenmail.util.DummySSLServerSocketFactory;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.RfqDocuments;
import ru.yurch.engflow.service.UniversalLetterComposer;
import ru.yurch.engflow.service.UniversalMailService;
import ru.yurch.engflow.service.UniversalMailService.Rendered;

/**
 * Real campaign transactions + real SMTPS and IMAPS, isolated on loopback. No
 * business tables exist in this fixture.
 */
@ResourceLock("greenmail-tls")
class UniversalMailRoundTripTest {

    private static final String FROM = "sender@example.test";
    private static final String FIRST = "first@example.test";
    private static final String SECOND = "second@example.test";
    private static final String OMITTED = "skipped@example.test";
    private static final String PASSWORD = "synthetic-loopback-only";
    private static final String FOLDER = "Копии";
    private static final String NAME = "Открытка.png";
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+j7F8AAAAASUVORK5CYII=");
    // A real, decodable 2 x 1 PNG, with valid IHDR/IDAT/IEND checksums.
    private static final byte[] CARD_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAIAAAB7QOjdAAAAD0lEQVR4nGP4z8DA8J8BAAf/Af8Bf4mnAAAAAElFTkSuQmCC");
    private static final String PDF_NAME = "Схема.pdf";
    private static final byte[] PDF = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);

    @TempDir
    static Path temp;

    @Test
    void individualSubmissionRoundTripsFilesAndRetriesOnlyTheMissingSentCopy() throws Exception {
        runFixture(temp, false);
    }

    @Test
    void embeddedGreetingCardRoundTripsAsCidAndRetriesOnlyTheMissingSentCopy() throws Exception {
        runFixture(temp, true);
    }

    private void runFixture(Path temp, boolean inline) throws Exception {
        Path keyfile = temp.resolve("localhost.p12");
        ensureKeyfile(keyfile);
        String previousStore = System.setProperty("greenmail.tls.keystore.file", keyfile.toString());
        String previousStorePassword = System.setProperty("greenmail.tls.keystore.password", "changeit");
        String previousKeyPassword = System.setProperty("greenmail.tls.key.password", "changeit");
        var fixture = new GreenMail(new ServerSetup[]{new ServerSetup(0, "127.0.0.1", "smtps"), new ServerSetup(0, "127.0.0.1", "imaps")});
        try {
            LoopbackTransport transport = loopbackTransport();
            for (String address : List.of(FROM, FIRST, SECOND, OMITTED)) {
                fixture.setUser(address, address, PASSWORD);
            }
            fixture.start();
            exercise(fixture, transport, inline);
            verifyImmutableCopies(transport);
        } finally {
            fixture.stop();
            restoreProperty("greenmail.tls.keystore.file", previousStore);
            restoreProperty("greenmail.tls.keystore.password", previousStorePassword);
            restoreProperty("greenmail.tls.key.password", previousKeyPassword);
        }
    }

    private void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private void exercise(GreenMail fixture, MailTransport transport, boolean inline) throws Exception {
        var ds = new SingleConnectionDataSource("jdbc:h2:mem:roundtrip_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE", "sa", "", true);
        try (ds) {
            verifyCampaign(ds, fixture, transport, inline);
        }
    }

    private void verifyCampaign(SingleConnectionDataSource ds, GreenMail fixture, MailTransport transport, boolean inline)
            throws Exception {
        var db = new JdbcTemplate(ds);
        db.execute("create table app_users(id bigint primary key)");
        db.update("insert into app_users values(17)");
        var lb = new SpringLiquibase();
        lb.setDataSource(ds);
        lb.setChangeLog("classpath:db/changelog/universal-mail-roundtrip.yaml");
        lb.afterPropertiesSet();

        var users = mock(CurrentUserService.class);
        var actor = mock(CurrentUserService.Actor.class);
        when(actor.id()).thenReturn(17L);
        when(users.require()).thenReturn(actor);
        var accounts = mock(MailAccountService.class);
        var settings = new MailAccountService.Settings(17, "fixture", "Инженер", FROM, FROM,
                "localhost", fixture.getSmtps().getPort(),
                "TLS", "localhost", fixture.getImaps().getPort(), "TLS", true, FOLDER);
        when(accounts.currentSettings()).thenReturn(Optional.of(settings));
        when(accounts.currentCredentials()).thenReturn(new MailAccountService.Credentials(settings, PASSWORD));
        var tx = new DataSourceTransactionManager(ds);
        var service = new UniversalMailService(db, users, accounts, transport, new OutgoingDelivery(transport), tx, 0);
        if (inline) {
            verifyInlineCampaign(db, fixture, transport, service, tx);
            return;
        }
        var preview = new TransactionTemplate(tx).execute(status -> service.preview("Новости", "Текст", null, List.of(
                new Rendered(FIRST, "Ирина", "", "Первое", "Ирина!", "<p>Ирина!</p>"),
                new Rendered(SECOND, "", "", "Второе", "Добрый день!", "<p>Добрый день!</p>"),
                new Rendered(OMITTED, "", "", "Третье", "Текст", "Текст")),
                List.of(new MockMultipartFile("uploads", NAME, "image/png", PNG),
                        new MockMultipartFile("uploads", "Схема.pdf", "application/pdf", PDF)),
                null, List.of()));
        assertNotNull(preview);
        var id = preview.id();
        assertTrue(service.history().isEmpty());
        var running = service.start(id, preview.revision(), List.of(1, 2));
        assertEquals(0, fixture.getReceivedMessages().length);
        // Missing Sent folder: SMTP must succeed independently. Do not retry SMTP.
        var first = service.next(id, running.revision());
        assertEquals("SENT", first.letters().getFirst().smtpState(), first.letters().getFirst().error());
        assertEquals("ERROR", first.letters().getFirst().copyState());
        assertEquals(first.revision(), service.next(id, running.revision()).revision());
        try (Store sent = connect(transport, fixture, FROM)) {
            assertTrue(sent.getFolder(FOLDER).create(Folder.HOLDS_MESSAGES));
        }
        var copy = service.retryCopy(id, 1, first.letters().getFirst().revision());
        assertEquals("SAVED", copy.letters().getFirst().copyState());
        var done = service.next(id, copy.revision());
        assertEquals("DONE", done.state());
        assertEquals("SAVED", done.letters().get(1).copyState());
        assertEquals("READY", done.letters().get(2).smtpState());
        service.next(id, done.revision());
        assertEquals(2, db.queryForObject("select count(*) from universal_mail_files", Integer.class));
        assertEquals(2, service.history().getFirst().accepted());
        String id1 = received(transport, fixture, FIRST, "Первое", "Ирина!");
        String id2 = received(transport, fixture, SECOND, "Второе", "Добрый день!");
        assertNotEquals(id1, id2);
        try (Store store = connect(transport, fixture, OMITTED)) {
            Folder folder = store.getFolder("INBOX");
            folder.open(Folder.READ_ONLY);
            assertEquals(0, folder.getMessageCount());
            folder.close(false);
        }
        try (Store store = connect(transport, fixture, FROM)) {
            Folder folder = store.getFolder(FOLDER);
            folder.open(Folder.READ_ONLY);
            assertEquals(2, folder.getMessageCount());
            assertEquals(id1, ((MimeMessage) folder.getMessage(1)).getMessageID());
            assertEquals(id2, ((MimeMessage) folder.getMessage(2)).getMessageID());
            folder.close(false);
        }
    }

    private void verifyInlineCampaign(
            JdbcTemplate db,
            GreenMail fixture,
            MailTransport transport,
            UniversalMailService service,
            DataSourceTransactionManager tx) throws Exception {
        String sourceSubject = "Greeting {{contactName}}";
        String sourceBody = "Dear {{contactName}}, " + UniversalLetterComposer.INLINE_MARKER + " Happy holidays, {{contactName}}!";
        var letters = List.of(renderCard(FIRST, "Alice", sourceSubject, sourceBody),
                renderCard(SECOND, "Bob", sourceSubject, sourceBody));
        var preview = new TransactionTemplate(tx).execute(status -> service.preview(sourceSubject, sourceBody, null, letters,
                List.of(new MockMultipartFile("uploads", PDF_NAME, "application/pdf", PDF)), null, List.of(),
                new MockMultipartFile("inlineImage", NAME, "image/png", CARD_PNG), false));
        assertNotNull(preview);
        var id = preview.id();
        assertEquals(2, preview.files().size());
        assertEquals(1L, preview.files().stream().filter(UniversalMailService.FileInfo::inlineImage).count());
        var card = preview.files().stream().filter(UniversalMailService.FileInfo::inlineImage).findFirst().orElseThrow();
        assertEquals(NAME, card.filename());
        assertEquals(CARD_PNG.length, card.size());
        var stored = service.download(id, card.position());
        assertEquals(UniversalLetterComposer.INLINE_CID, stored.contentId());
        assertArrayEquals(CARD_PNG, stored.data());
        assertEquals(letters.get(0).html(), preview.letters().getFirst().html());
        assertTrue(service.history().isEmpty());

        var running = service.start(id, preview.revision(), List.of(1, 2));
        assertEquals(0, fixture.getReceivedMessages().length);
        var first = service.next(id, running.revision());
        assertEquals("SENT", first.letters().getFirst().smtpState(), first.letters().getFirst().error());
        assertEquals("ERROR", first.letters().getFirst().copyState());
        assertEquals(first.revision(), service.next(id, running.revision()).revision());
        try (Store sent = connect(transport, fixture, FROM)) {
            assertTrue(sent.getFolder(FOLDER).create(Folder.HOLDS_MESSAGES));
        }
        var copy = service.retryCopy(id, 1, first.letters().getFirst().revision());
        assertEquals("SAVED", copy.letters().getFirst().copyState());
        var done = service.next(id, copy.revision());
        assertEquals("DONE", done.state());
        assertEquals("SAVED", done.letters().get(1).copyState());
        service.next(id, done.revision());
        assertEquals(2, db.queryForObject("select count(*) from universal_mail_files", Integer.class));
        assertEquals(2, service.history().getFirst().accepted());

        String firstId = receivedCard(transport, fixture, letters.get(0));
        String secondId = receivedCard(transport, fixture, letters.get(1));
        assertNotEquals(firstId, secondId);
        try (Store sent = connect(transport, fixture, FROM)) {
            Folder copies = sent.getFolder(FOLDER);
            copies.open(Folder.READ_ONLY);
            assertEquals(2, copies.getMessageCount());
            assertEquals(firstId, verifyCardMessage((MimeMessage) copies.getMessage(1), letters.get(0)));
            assertEquals(secondId, verifyCardMessage((MimeMessage) copies.getMessage(2), letters.get(1)));
            copies.close(false);
        }
    }

    private Rendered renderCard(String email, String name, String subject, String body) {
        var rendered = UniversalLetterComposer.render(subject, body, new RfqDocuments.Recipient(email, name, null, null, ""),
                "Sender", "", LocalDate.of(2026, 12, 31));
        assertEquals("Greeting " + name, rendered.subject());
        assertEquals("Dear " + name + ", " + UniversalLetterComposer.INLINE_HTML + " Happy holidays, " + name + "!", rendered.html());
        assertTrue(rendered.plain().startsWith("Dear " + name + ", "));
        assertTrue(rendered.plain().endsWith(" Happy holidays, " + name + "!"));
        assertTrue(!rendered.plain().contains(UniversalLetterComposer.INLINE_MARKER));
        return new Rendered(email, name, "", rendered.subject(), rendered.plain(), rendered.html());
    }

    private String receivedCard(MailTransport transport, GreenMail fixture, Rendered expected) throws Exception {
        try (Store store = connect(transport, fixture, expected.email())) {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            assertEquals(1, inbox.getMessageCount());
            String messageId = verifyCardMessage((MimeMessage) inbox.getMessage(1), expected);
            inbox.close(false);
            return messageId;
        }
    }

    private String verifyCardMessage(MimeMessage message, Rendered expected) throws Exception {
        assertEquals(1, message.getAllRecipients().length);
        assertEquals(expected.email(), ((InternetAddress) message.getRecipients(Message.RecipientType.TO)[0]).getAddress());
        assertNull(message.getHeader("Cc"));
        assertNull(message.getHeader("Bcc"));
        assertEquals(expected.subject(), message.getSubject());
        assertTrue(message.isMimeType("multipart/mixed"));
        var mixed = (Multipart) message.getContent();
        assertEquals(2, mixed.getCount());
        assertTrue(mixed.getBodyPart(0).isMimeType("multipart/related"));
        var related = (Multipart) mixed.getBodyPart(0).getContent();
        assertEquals(2, related.getCount());
        assertTrue(related.getBodyPart(0).isMimeType("multipart/alternative"));
        var alternative = (Multipart) related.getBodyPart(0).getContent();
        assertEquals(2, alternative.getCount());
        assertTrue(alternative.getBodyPart(0).isMimeType("text/plain"));
        assertEquals(expected.plain(), alternative.getBodyPart(0).getContent().toString().strip());
        assertTrue(alternative.getBodyPart(1).isMimeType("text/html"));
        assertEquals(expected.html(), alternative.getBodyPart(1).getContent().toString().strip());

        var card = related.getBodyPart(1);
        assertTrue(card.isMimeType("image/png"));
        assertEquals(Part.INLINE, card.getDisposition());
        assertArrayEquals(new String[]{"<" + UniversalLetterComposer.INLINE_CID + ">"}, card.getHeader("Content-ID"));
        assertArrayEquals(CARD_PNG, card.getInputStream().readAllBytes());
        var attachment = mixed.getBodyPart(1);
        assertTrue(attachment.isMimeType("application/pdf"));
        assertEquals(Part.ATTACHMENT, attachment.getDisposition());
        assertNull(attachment.getHeader("Content-ID"));
        assertEquals(PDF_NAME, attachment.getFileName());
        assertArrayEquals(PDF, attachment.getInputStream().readAllBytes());
        String id = message.getMessageID();
        assertNotNull(id);
        return id;
    }

    private void verifyImmutableCopies(LoopbackTransport transport) {
        assertEquals(2, transport.submissions.size());
        assertEquals(2, transport.copies.size());
        for (int i = 0; i < transport.submissions.size(); i++) {
            var original = transport.submissions.get(i);
            var copy = transport.copies.get(i);
            assertEquals(original.messageId(), copy.messageId());
            assertArrayEquals(original.mime(), copy.mime());
        }
    }

    private Store connect(MailTransport transport, GreenMail fixture, String address) throws Exception {
        var store = transport.session("imap", "TLS").getStore("imap");
        store.connect("localhost", fixture.getImaps().getPort(), address, PASSWORD);
        return store;
    }

    private String received(MailTransport transport, GreenMail fixture, String address, String subject, String body) throws Exception {
        try (Store store = connect(transport, fixture, address)) {
            Folder inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            assertEquals(1, inbox.getMessageCount());
            var message = (MimeMessage) inbox.getMessage(1);
            assertEquals(1, message.getAllRecipients().length);
            assertEquals(address, ((InternetAddress) message.getRecipients(Message.RecipientType.TO)[0]).getAddress());
            assertNull(message.getHeader("Cc"));
            assertNull(message.getHeader("Bcc"));
            assertEquals(subject, message.getSubject());
            var mixed = (Multipart) message.getContent();
            var alternative = (Multipart) mixed.getBodyPart(0).getContent();
            assertEquals(body, alternative.getBodyPart(0).getContent().toString().strip());
            assertEquals("<p>" + body + "</p>", alternative.getBodyPart(1).getContent().toString().strip());
            assertEquals(NAME, mixed.getBodyPart(1).getFileName());
            assertArrayEquals(PNG, mixed.getBodyPart(1).getInputStream().readAllBytes());
            assertEquals("Схема.pdf", mixed.getBodyPart(2).getFileName());
            assertArrayEquals(PDF, mixed.getBodyPart(2).getInputStream().readAllBytes());
            String messageId = message.getMessageID();
            assertNotNull(messageId);
            inbox.close(false);
            return messageId;
        }
    }

    private void ensureKeyfile(Path keyfile) throws Exception {
        if (Files.exists(keyfile)) {
            return;
        }
        String exe = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", exe).toString(),
                "-genkeypair", "-alias", "fixture", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost",
                "-ext", "SAN=DNS:localhost", "-validity", "2", "-keystore", keyfile.toString(), "-storetype", "PKCS12",
                "-storepass", "changeit", "-keypass", "changeit", "-noprompt").redirectErrorStream(true).start();
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue());
    }

    private LoopbackTransport loopbackTransport() throws Exception {
        // GreenMail retains a process-wide TLS socket factory. The active keystore
        // may already contain the ephemeral fixture generated by another TLS test.
        // Trust that exact in-memory localhost certificate, not a received peer
        // certificate and never the system trust store or a trust-all manager.
        var factory = (DummySSLServerSocketFactory) DummySSLServerSocketFactory.getDefault();
        var certificate = (X509Certificate) factory.getKeyStore().getCertificate("fixture");
        assertNotNull(certificate);
        assertEquals("CN=localhost", certificate.getSubjectX500Principal().getName());
        assertEquals(certificate.getSubjectX500Principal(), certificate.getIssuerX500Principal());
        assertTrue(certificate.getSubjectAlternativeNames().stream().anyMatch(name -> Integer.valueOf(2).equals(name.get(0))
                && "localhost".equals(name.get(1))));
        certificate.checkValidity();
        certificate.verify(certificate.getPublicKey());
        var certs = KeyStore.getInstance(KeyStore.getDefaultType());
        certs.load(null, null);
        certs.setCertificateEntry("localhost", certificate);
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(certs);
        var trusted = SSLContext.getInstance("TLS");
        trusted.init(null, trust.getTrustManagers(), null);
        return new LoopbackTransport(trusted);
    }

    private static final class LoopbackTransport extends MailTransport {

        private final SSLContext trusted;
        private final List<Prepared> submissions = new ArrayList<>();
        private final List<Prepared> copies = new ArrayList<>();

        LoopbackTransport(SSLContext trusted) {
            this.trusted = trusted;
        }

        @Override
        public SmtpResult send(MailAccountService.Credentials credentials, Prepared prepared) {
            submissions.add(prepared);
            return super.send(credentials, prepared);
        }

        @Override
        public CopyResult saveCopy(MailAccountService.Credentials credentials, Prepared prepared, CopyMarker marker) {
            copies.add(prepared);
            return super.saveCopy(credentials, prepared, marker);
        }

        @Override
        Session session(String protocol, String mode) {
            var session = super.session(protocol, mode);
            session.getProperties().put("mail." + protocol + ".ssl.socketFactory", trusted.getSocketFactory());
            return session;
        }

        @Override
        long[] copyWaits() {
            return new long[]{10, 30};
        }
    }
}
