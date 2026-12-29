package ru.yurch.engflow.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Random;
import java.util.UUID;
import javax.imageio.ImageIO;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.security.CurrentUserService;

@SpringBootTest(
        properties = {
                "spring.datasource.url=jdbc:h2:mem:universal_mail;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
                "engflow.mail.universal-delay-ms=0"})
@ActiveProfiles("test")
@WithMockUser(username = "test-admin", roles = "ADMIN")
class UniversalMailWorkflowTest {

    @Autowired
    UniversalMailService service;
    @Autowired
    CurrentUserService users;
    @Autowired
    JdbcTemplate db;
    @MockitoBean
    MailTransport transport;
    @MockitoBean
    MailAccountService accounts;

    private MailAccountService.Settings settings;

    @BeforeEach
    void connect() {
        settings = new MailAccountService.Settings(users.require().id(), "fixture", "Тест", "user@example.test", "login",
                "localhost", 465, "TLS", "localhost", 993, "TLS", true, "Sent");
        when(accounts.currentSettings()).thenReturn(Optional.of(settings));
        when(accounts.currentCredentials()).thenReturn(new MailAccountService.Credentials(settings, "fixture"));
        when(transport.prepareIndividual(any(), any(), any(), any(), any(), any(), any())).thenCallRealMethod();
        when(transport.captureSentMarker(any())).thenReturn(new MailTransport.MarkerResult(
                new MailTransport.CopyMarker("Sent", 100, 1, "7".repeat(64)), null));
        when(transport.send(any(), any())).thenReturn(new MailTransport.SmtpResult(MailTransport.SmtpStatus.SENT, null));
        doReturn(new MailTransport.CopyResult(MailTransport.CopyStatus.SAVED, null)).when(transport).saveCopy(any(), any(), any());
    }

    private UniversalMailService.Rendered recipient(String address) {
        return new UniversalMailService.Rendered(address, "Анна", "", "Поздравление", "Добрый день!", "<p>Добрый день!</p>");
    }

    private UniversalMailService.Batch preview() {
        return service.preview("Поздравление", "Добрый день!", 0L,
                List.of(recipient("one@example.test"), recipient("two@example.test"), recipient("three@example.test")),
                List.of(), null, List.of());
    }

    @Test
    void commandsAreExplicitSelectedOnlyRevisionGuardedAndStoppable() {
        var batch = preview();
        assertThat(service.history()).extracting(UniversalMailService.History::id).doesNotContain(batch.id());
        assertThat(service.next(batch.id(), batch.revision()).state()).isEqualTo("PREVIEW");
        var started = service.start(batch.id(), batch.revision(), List.of(1, 3));
        verify(transport, never()).send(any(), any());
        var first = service.next(batch.id(), started.revision());
        assertThat(first.letters()).extracting(UniversalMailService.Letter::smtpState).containsExactly("SENT", "READY", "QUEUED");
        assertThat(first.letters().getFirst().copyState()).isEqualTo("SAVED");
        service.next(batch.id(), started.revision());
        var stopped = service.stop(batch.id());
        assertThat(service.next(batch.id(), stopped.revision()).letters()).extracting(UniversalMailService.Letter::smtpState)
                .containsExactly("SENT", "READY", "STOPPED");
        verify(transport).send(any(), any());
        assertThatThrownBy(() -> service.start(batch.id(), stopped.revision(), List.of(1, 3)))
                .isInstanceOf(IllegalArgumentException.class);
        var resumed = service.start(batch.id(), stopped.revision(), List.of(3));
        assertThat(service.next(batch.id(), resumed.revision()).state()).isEqualTo("DONE");
        var capture = ArgumentCaptor.forClass(MailTransport.Prepared.class);
        verify(transport, times(2)).send(any(), capture.capture());
        assertThat(capture.getAllValues()).extracting(MailTransport.Prepared::messageId).doesNotHaveDuplicates();
        var summary = service.history().stream().filter(h -> h.id().equals(batch.id())).findFirst().orElseThrow();
        assertThat(summary.accepted()).isEqualTo(2);
        assertThat(summary.total()).isEqualTo(2);
    }

    @Test
    void uncertainSmtpCannotBeRetriedAndStopsRemainingLetters() {
        when(transport.send(any(), any())).thenReturn(new MailTransport.SmtpResult(MailTransport.SmtpStatus.UNKNOWN, "timeout"));
        var batch = preview();
        var started = service.start(batch.id(), batch.revision(), List.of(1, 2));
        var stopped = service.next(batch.id(), started.revision());
        assertThat(stopped.state()).isEqualTo("PAUSED");
        assertThat(stopped.letters()).extracting(UniversalMailService.Letter::smtpState).containsExactly("UNKNOWN", "STOPPED", "READY");
        assertThatThrownBy(() -> service.start(batch.id(), stopped.revision(), List.of(1))).isInstanceOf(IllegalArgumentException.class);
        verify(transport, never()).saveCopy(any(), any(), any());
    }

    @Test
    void confirmedSmtpErrorRequiresExplicitFreshRetry() {
        when(transport.send(any(), any())).thenReturn(new MailTransport.SmtpResult(MailTransport.SmtpStatus.ERROR, "rejected"),
                new MailTransport.SmtpResult(MailTransport.SmtpStatus.SENT, null));
        var batch = preview();
        var started = service.start(batch.id(), batch.revision(), List.of(1, 2));
        var failed = service.next(batch.id(), started.revision());
        assertThat(failed.letters()).extracting(UniversalMailService.Letter::smtpState).containsExactly("ERROR", "STOPPED", "READY");
        var repeat = service.start(batch.id(), failed.revision(), List.of(1));
        assertThat(service.next(batch.id(), repeat.revision()).letters().getFirst().smtpState()).isEqualTo("SENT");
    }

    @Test
    void failedImapUsesOriginalWireAndSharedFileDataNeverReentersSmtp() {
        byte[] content = new byte[32000];
        Arrays.fill(content, (byte) 'p');
        System.arraycopy("%PDF-1.6".getBytes(StandardCharsets.US_ASCII), 0, content, 0, 8);
        var upload = new MockMultipartFile("files", "Схема.pdf", "application/octet-stream", content);
        var batch = service.preview("Схема", "Добрый день!", null, List.of(recipient("one@example.test")),
                List.of(upload), null, List.of());
        when(transport.saveCopy(any(), any(), any())).thenReturn(new MailTransport.CopyResult(MailTransport.CopyStatus.ERROR, "fixture"),
                new MailTransport.CopyResult(MailTransport.CopyStatus.SAVED, null));
        var started = service.start(batch.id(), batch.revision(), List.of(1));
        var failed = service.next(batch.id(), started.revision()).letters().getFirst();
        assertThat(failed.smtpState()).isEqualTo("SENT");
        assertThat(failed.copyState()).isEqualTo("ERROR");
        byte[] snapshot = db.queryForObject("select mime_parts from universal_mail_letters where batch_id=?", byte[].class, batch.id());
        assertThat(snapshot.length).isLessThan(content.length / 2);
        var recovered = service.retryCopy(batch.id(), 1, failed.revision()).letters().getFirst();
        service.retryCopy(batch.id(), 1, failed.revision());
        assertThat(recovered.copyState()).isEqualTo("SAVED");
        var sent = ArgumentCaptor.forClass(MailTransport.Prepared.class);
        var copies = ArgumentCaptor.forClass(MailTransport.Prepared.class);
        verify(transport).send(any(), sent.capture());
        verify(transport, times(2)).saveCopy(any(), copies.capture(), any());
        for (var copy : copies.getAllValues()) {
            assertThat(copy.mime()).isEqualTo(sent.getValue().mime());
            assertThat(copy.messageId()).isEqualTo(sent.getValue().messageId());
        }
        assertThat(service.download(batch.id(), 1).data()).isEqualTo(content);
        assertThat(service.preview(batch.sourceSubject(), batch.sourceBody(), 0L, List.of(recipient("new@example.test")),
                List.of(), batch.id(), List.of(1)).files())
                .extracting(UniversalMailService.FileInfo::filename).containsExactly("Схема.pdf");
        verify(transport).send(any(), any());
    }

    private static byte[] card(String format) throws IOException {
        var image = new BufferedImage(160, 160, BufferedImage.TYPE_INT_RGB);
        var random = new Random(7);
        for (int x = 0; x < image.getWidth(); x++) {
            for (int y = 0; y < image.getHeight(); y++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        try (var bytes = new ByteArrayOutputStream()) {
            assertThat(ImageIO.write(image, format, bytes)).isTrue();
            return bytes.toByteArray();
        }
    }

    private UniversalMailService.Rendered inlineLetter() {
        return new UniversalMailService.Rendered("one@example.test", "Анна", "", "Поздравление", "Привет! [Открытка]",
                "<p>Привет!</p>" + UniversalLetterComposer.INLINE_HTML);
    }

    @Test
    void inlineImageSharesAttachmentStorageAndPreservesWireForCopyRetryAndReuse() throws Exception {
        byte[] image = card("png");
        byte[] pdf = "%PDF-1.6 fixture".getBytes(StandardCharsets.US_ASCII);
        var upload = new MockMultipartFile("inlineImage", "Открытка.png", "application/octet-stream", image);
        var attachment = new MockMultipartFile("files", "Схема.pdf", "application/pdf", pdf);
        String body = "Привет! " + UniversalLetterComposer.INLINE_MARKER;
        var batch = service.preview("Поздравление", body, 0L, List.of(inlineLetter()), List.of(attachment), null, List.of(), upload, false);
        assertThat(batch.files()).extracting(UniversalMailService.FileInfo::inlineImage).containsExactly(true, false);
        assertThat(service.download(batch.id(), 1).contentId()).isEqualTo(UniversalLetterComposer.INLINE_CID);
        assertThat(service.download(batch.id(), 1).data()).isEqualTo(image);
        assertThat(service.download(batch.id(), 2).contentId()).isNull();
        when(transport.saveCopy(any(), any(), any())).thenReturn(new MailTransport.CopyResult(MailTransport.CopyStatus.ERROR, "fixture"),
                new MailTransport.CopyResult(MailTransport.CopyStatus.SAVED, null));
        var started = service.start(batch.id(), batch.revision(), List.of(1));
        var failed = service.next(batch.id(), started.revision()).letters().getFirst();
        assertThat(failed.copyState()).isEqualTo("ERROR");
        assertThat(failed.smtpState()).isEqualTo("SENT");
        assertThat(db.queryForObject("select count(*) from universal_mail_files where batch_id=?", Integer.class, batch.id()))
                .isEqualTo(2);
        byte[] snapshot = db.queryForObject("select mime_parts from universal_mail_letters where batch_id=?", byte[].class, batch.id());
        assertThat(snapshot.length).isLessThan(image.length / 2);
        assertThat(service.retryCopy(batch.id(), 1, failed.revision()).letters().getFirst().copyState()).isEqualTo("SAVED");
        var sent = ArgumentCaptor.forClass(MailTransport.Prepared.class);
        var copies = ArgumentCaptor.forClass(MailTransport.Prepared.class);
        verify(transport).send(any(), sent.capture());
        verify(transport, times(2)).saveCopy(any(), copies.capture(), any());
        var message = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(sent.getValue().mime()));
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        var mixed = (MimeMultipart) message.getContent();
        assertThat(mixed.getCount()).isEqualTo(2);
        var relatedPart = mixed.getBodyPart(0);
        assertThat(relatedPart.isMimeType("multipart/related")).isTrue();
        var related = (MimeMultipart) relatedPart.getContent();
        assertThat(related.getCount()).isEqualTo(2);
        var alternative = (MimeMultipart) related.getBodyPart(0).getContent();
        assertThat(alternative.getBodyPart(0).isMimeType("text/plain")).isTrue();
        assertThat(alternative.getBodyPart(1).getContent().toString()).contains(UniversalLetterComposer.INLINE_HTML);
        var imagePart = related.getBodyPart(1);
        assertThat(imagePart.getDisposition()).isEqualTo(Part.INLINE);
        assertThat(imagePart.getHeader("Content-ID")).containsExactly("<" + UniversalLetterComposer.INLINE_CID + ">");
        assertThat(imagePart.getInputStream().readAllBytes()).isEqualTo(image);
        assertThat(mixed.getBodyPart(1).getDisposition()).isEqualTo(Part.ATTACHMENT);
        assertThat(mixed.getBodyPart(1).getInputStream().readAllBytes()).isEqualTo(pdf);
        for (var copy : copies.getAllValues()) {
            assertThat(copy.mime()).isEqualTo(sent.getValue().mime());
            assertThat(copy.messageId()).isEqualTo(sent.getValue().messageId());
        }
        var cloned = service.preview("Поздравление", body, 0L, List.of(inlineLetter()), List.of(), batch.id(), List.of(2), null, true);
        assertThat(cloned.files()).extracting(UniversalMailService.FileInfo::inlineImage).containsExactly(true, false);
        assertThat(service.download(cloned.id(), 1).data()).isEqualTo(image);
        var removed = service.preview("Поздравление", "Привет!", 0L, List.of(recipient("two@example.test")), List.of(),
                batch.id(), List.of(2), null, false);
        assertThat(removed.files()).extracting(UniversalMailService.FileInfo::inlineImage).containsExactly(false);
        assertThat(service.download(removed.id(), 1).data()).isEqualTo(pdf);
        verify(transport).send(any(), any());
    }

    @Test
    void inlineMarkerOnlyAcceptsOneDecodableImageWithMatchingRenderedHtml() throws IOException {
        String body = UniversalLetterComposer.INLINE_MARKER;
        var image = new MockMultipartFile("inlineImage", "Открытка.jpg", "image/jpeg", card("jpg"));
        assertThat(service.preview("Поздравление", body, 0L, List.of(inlineLetter()), List.of(), null, List.of(), image, false).files())
                .extracting(UniversalMailService.FileInfo::inlineImage).containsExactly(true);
        assertThatThrownBy(() -> service.preview("Поздравление", body, 0L, List.of(inlineLetter()), List.of(),
                null, List.of(), null, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.preview("Поздравление", "Привет!", 0L, List.of(inlineLetter()), List.of(),
                null, List.of(), image, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.preview("Поздравление", body + body, 0L, List.of(inlineLetter()), List.of(),
                null, List.of(), image, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.preview("Поздравление", body, 0L, List.of(recipient("one@example.test")), List.of(),
                null, List.of(), image, false)).isInstanceOf(IllegalArgumentException.class);
        var corrupt = new MockMultipartFile("inlineImage", "bad.png", "image/png", new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10});
        assertThatThrownBy(() -> service.preview("Поздравление", body, 0L, List.of(inlineLetter()), List.of(),
                null, List.of(), corrupt, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.preview("Поздравление", body, 0L, List.of(inlineLetter()), List.of(),
                null, List.of(), image, true)).isInstanceOf(IllegalArgumentException.class);
        verify(transport, never()).send(any(), any());
    }

    @Test
    void attemptsCannotBeStolenOrRecoveredAsFreshSmtp() {
        var batch = preview();
        assertThatThrownBy(() -> service.get(UUID.randomUUID())).isInstanceOf(AccessDeniedException.class);
        var started = service.start(batch.id(), batch.revision(), List.of(1, 2));
        db.update("""
                update universal_mail_letters set smtp_state='SENDING',started_at=? where batch_id=? and position_no=1
                """, OffsetDateTime.now().minusHours(1), batch.id());
        var paused = service.next(batch.id(), started.revision());
        assertThat(paused.state()).isEqualTo("PAUSED");
        assertThat(paused.letters().getFirst().smtpState()).isEqualTo("UNKNOWN");
        assertThatThrownBy(() -> service.start(batch.id(), paused.revision(), List.of(1))).isInstanceOf(IllegalArgumentException.class);
        verify(transport, never()).send(any(), any());
    }

    @Test
    void uploadAndRecipientValidationRejectsForgedInputs() {
        var valid = List.of(recipient("one@example.test"));
        assertThatThrownBy(() -> service.preview("Title", "Body", null, List.of(valid.getFirst(), recipient("ONE@example.test")),
                List.of(), null, List.of())).isInstanceOf(IllegalArgumentException.class);
        for (var name : List.of("../Схема.pdf", "file.exe", "wrong.png", "x\r\nFoo.pdf")) {
            var file = new MockMultipartFile("files", name, "application/pdf", "%PDF-1.6".getBytes(StandardCharsets.UTF_8));
            assertThatThrownBy(() -> service.preview("Title", "Body", null, valid, List.of(file), null, List.of()))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        var tooMany = new ArrayList<UniversalMailService.Rendered>();
        for (int i = 0; i < 101; i++) {
            tooMany.add(recipient("user" + i + "@example.test"));
        }
        assertThatThrownBy(() -> service.preview("Title", "Body", null, tooMany, List.of(), null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        verify(transport, never()).send(any(), any());
    }

    @Test
    void enabledOrdinaryUserCanSendButOnlyOwnLettersAndNoProcurementWrites() {
        var admin = SecurityContextHolder.getContext().getAuthentication();
        var adminBatch = preview();
        db.update("""
                insert into app_users(username,password_hash,full_name,enabled,security_version,created_at,updated_at)
                values('personal-mail-owner','fixture hash','Personal owner',true,0,current_timestamp,current_timestamp)
                """);
        long owner = db.queryForObject("select id from app_users where username='personal-mail-owner'", Long.class);
        db.update("insert into app_user_roles(app_user_id,role) values(?,'USER')", owner);
        long procurements = db.queryForObject("select count(*) from procurements", Long.class);
        long requests = db.queryForObject("select count(*) from supplier_requests", Long.class);
        long invoices = db.queryForObject("select count(*) from supplier_invoices", Long.class);
        UUID personalId;
        try {
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    "personal-mail-owner", "", List.of(new SimpleGrantedAuthority("ROLE_USER"))));
            var personalSettings = new MailAccountService.Settings(owner, "fixture", "Personal owner", "owner@example.test", "login",
                    "localhost", 465, "TLS", "localhost", 993, "TLS", false, null);
            when(accounts.currentSettings()).thenReturn(Optional.of(personalSettings));
            when(accounts.currentCredentials()).thenReturn(new MailAccountService.Credentials(personalSettings, "fixture"));
            assertThatThrownBy(() -> service.get(adminBatch.id())).isInstanceOf(AccessDeniedException.class);
            var personal = service.preview("Independent letter", "Test", null,
                    List.of(recipient("recipient@example.test")), List.of(), null, List.of());
            personalId = personal.id();
            var started = service.start(personalId, personal.revision(), List.of(1));
            var sent = service.next(personalId, started.revision());
            assertThat(sent.letters().getFirst().smtpState()).isEqualTo("SENT");
            assertThat(service.history()).extracting(UniversalMailService.History::id).containsExactly(personalId);
        } finally {
            SecurityContextHolder.getContext().setAuthentication(admin);
        }
        assertThatThrownBy(() -> service.get(personalId)).isInstanceOf(AccessDeniedException.class);
        assertThat(db.queryForObject("select count(*) from procurements", Long.class)).isEqualTo(procurements);
        assertThat(db.queryForObject("select count(*) from supplier_requests", Long.class)).isEqualTo(requests);
        assertThat(db.queryForObject("select count(*) from supplier_invoices", Long.class)).isEqualTo(invoices);
    }
}
