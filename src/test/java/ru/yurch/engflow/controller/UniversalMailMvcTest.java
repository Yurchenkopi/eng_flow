package ru.yurch.engflow.controller;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.service.UniversalLetterComposer;
import ru.yurch.engflow.service.UniversalMailService;
import ru.yurch.engflow.service.UniversalMailService.Batch;
import ru.yurch.engflow.service.UniversalMailService.FileInfo;
import ru.yurch.engflow.service.UniversalMailService.Letter;
import ru.yurch.engflow.service.UniversalMailService.Rendered;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:letters_ui;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@Transactional
class UniversalMailMvcTest {

    private static final String USER = "ordinary-letter-user";
    private static final String ROOT = "/letters";
    private static final String TO = "a@example.test";
    private static final String SUBJECT = "Документы: {{contactName}}";
    private static final String BODY = "{{greeting}}\n**Документы** от {{userName}}";
    private static final String SENDER = "sender@example.test";
    private final UUID id = UUID.randomUUID();
    @Autowired
    private WebApplicationContext context;
    @Autowired
    private JdbcTemplate db;
    @MockitoBean
    private UniversalMailService mail;
    @MockitoBean
    private MailAccountService accounts;
    @MockitoBean
    private MailTransport transport;
    private MockMvc mvc;

    @BeforeEach
    void init() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        db.update("""
                insert into app_users(username,password_hash,full_name,enabled,security_version,created_at,updated_at)
                values (?,'test only','Инженер',true,0,current_timestamp,current_timestamp)
                """, USER);
        db.update("insert into app_user_roles(app_user_id,role) select id,'USER' from app_users where username=?", USER);
        when(accounts.currentSettings()).thenReturn(Optional.of(new MailAccountService.Settings(1, "test", "Инженер",
                SENDER, "login", "local", 1, "TLS", "local", 2, "TLS", true, null)));
    }

    private Batch batch(String state) {
        return new Batch(id, SENDER, SUBJECT, BODY, 0L, OffsetDateTime.now(), state, 3,
                List.of(new Letter(1, TO, "Иван", "Организация", "Документы: Иван", "Иван", "<strong>Иван</strong>",
                        "PREVIEW".equals(state) ? "READY" : "SENT", "PREVIEW".equals(state) ? "NONE" : "ERROR", null, 2),
                        new Letter(2, "b@example.test", "", "", "Документы:", "Добрый день!", "Добрый день!", "READY", "NONE", null, 0)),
                List.of(new FileInfo(1, "Поздравление.png", 532)));
    }

    @Test
    void composerAvailableToOrdinaryUsersWithAccountMenuLinkAndWithoutRfqControls() throws Exception {
        var html = mvc.perform(get(ROOT).with(user(USER))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("Отправить письмо", "История отправки", "Без шаблона", "Без подписи", SENDER, "Вставить список",
                "/letters/preview", "multipart/form-data").doesNotContain("Управление шаблонами", "{{items}}", "Позиции запроса");
        verifyNoInteractions(mail, transport);
    }

    @Test
    void actualPersonalizedPreviewAcceptsBulkNamesAndAttachmentsWithoutDispatching() throws Exception {
        var expected = batch("PREVIEW");
        when(mail.preview(eq(SUBJECT), eq(BODY), eq(0L), any(), any(), isNull(), any())).thenReturn(expected);
        var file = new MockMultipartFile("uploads", "Поздравление.png", "image/png", new byte[]{1, 2, 3});
        mvc.perform(multipart(ROOT + "/preview").file(file).with(user(USER)).with(csrf())
                .param("subject", SUBJECT).param("body", BODY)
                .param("email", TO).param("contactName", "Иван").param("pasted", "b@example.test; c@example.test,\nd@example.test"))
                .andExpect(redirectedUrl(ROOT + "/" + id));
        ArgumentCaptor<List<Rendered>> captured = ArgumentCaptor.captor();
        verify(mail).preview(eq(SUBJECT), eq(BODY), eq(0L), captured.capture(), eq(List.of(file)), isNull(), eq(List.of()));
        var messages = captured.getValue();
        assertThat(messages).hasSize(4);
        assertThat(messages.getFirst().html()).contains("Иван", "<strong>Документы</strong>", "Инженер").doesNotContain("{{", "<table");
        assertThat(messages.get(1).html()).contains("Добрый день!");
        assertThat(messages.getLast().email()).isEqualTo("d@example.test");
        verify(mail, never()).start(any(), eq(3L), any());
        verifyNoInteractions(transport);
    }

    @Test
    void invalidDuplicatePreservesUserInputAndDoesNotSave() throws Exception {
        var html = mvc.perform(multipart(ROOT + "/preview").with(user(USER)).with(csrf()).param("email", TO)
                .param("contactName", "Иван").param("pasted", "A@example.test").param("subject", SUBJECT).param("body", BODY))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("Повторяющийся адрес", SUBJECT, "Иван", "A@example.test");
        verifyNoInteractions(mail, transport);
    }

    @Test
    void previewCanSwitchRecipientAndReuseOwnAttachmentWithoutNetworkOperation() throws Exception {
        when(mail.get(id)).thenReturn(batch("PREVIEW"));
        String path = ROOT + "/" + id;
        var preview = mvc.perform(get(path).with(user(USER))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(preview).contains("<strong>Иван</strong>", "Поздравление.png", path + "/start", "b@example.test");
        var second = mvc.perform(get(path + "/messages/2").with(user(USER))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(second).contains("Кому: b@example.test", "Добрый день!", "Поздравление.png").doesNotContain("<strong>Иван</strong>");
        var reused = mvc.perform(get(path + "/reuse").with(user(USER))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(reused).contains(SUBJECT, "Поздравление.png", "retained", "Иван", "b@example.test", "/letters/preview");
        verifyNoInteractions(transport);
    }

    @Test
    void progressShowsAcceptedSmtpAndExplicitCopyOnlyRetryWithCsrf() throws Exception {
        String path = ROOT + "/" + id;
        when(mail.get(id)).thenReturn(batch("DONE"));
        var html = mvc.perform(get(path).with(user(USER))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("Принято SMTP", "Повторить только сохранение", "Не подтверждена").doesNotContain("Доставлено");
        mvc.perform(post(path + "/copies/1").param("revision", "2").with(user(USER))).andExpect(status().isForbidden());
        mvc.perform(post(path + "/copies/1").param("revision", "2").with(user(USER)).with(csrf())).andExpect(redirectedUrl(path));
        verify(mail).retryCopy(id, 1, 2);
        verifyNoInteractions(transport);
    }

    @Test
    void forbiddenLetterIsNotDisclosedFromEitherReadEntry() throws Exception {
        when(mail.get(id)).thenThrow(new AccessDeniedException("Недоступно"));
        String path = ROOT + "/" + id;
        mvc.perform(get(path).with(user(USER))).andExpect(status().isForbidden());
        mvc.perform(get(path + "/reuse").with(user(USER))).andExpect(status().isForbidden());
        verifyNoInteractions(transport);
    }

    private Batch inlineBatch() {
        return new Batch(id, SENDER, SUBJECT, "{{image}}", 0L, OffsetDateTime.now(), "PREVIEW", 1,
                List.of(new Letter(1, TO, "Иван", "", "Поздравление", "[Изображение: открытка]",
                        UniversalLetterComposer.INLINE_HTML, "READY", "NONE", null, 0)),
                List.of(new FileInfo(1, "Открытка.png", 75, true), new FileInfo(2, "Отдельный.png", 80)));
    }

    @Test
    void inlineImageMultipartPreviewStoresCidNotBrowserUrlAndRequiresMarker() throws Exception {
        var picture = new MockMultipartFile("inlineUpload", "Открытка.png", "image/png", new byte[]{1, 2, 3});
        when(mail.preview(eq(SUBJECT), eq("{{image}}"), eq(0L), any(), any(), isNull(), any(), eq(picture), eq(false)))
                .thenReturn(inlineBatch());
        mvc.perform(multipart(ROOT + "/preview").file(picture).with(user(USER)).with(csrf())
                .param("subject", SUBJECT).param("body", "{{image}}").param("email", TO).param("contactName", "Иван"))
                .andExpect(redirectedUrl(ROOT + "/" + id));
        ArgumentCaptor<List<Rendered>> captured = ArgumentCaptor.captor();
        verify(mail).preview(eq(SUBJECT), eq("{{image}}"), eq(0L), captured.capture(), eq(List.of()), isNull(), eq(List.of()),
                eq(picture), eq(false));
        assertThat(captured.getValue().getFirst().html()).isEqualTo(UniversalLetterComposer.INLINE_HTML);
        mvc.perform(multipart(ROOT + "/preview").with(user(USER)).with(csrf()).param("subject", SUBJECT)
                .param("body", "{{image}}").param("email", TO).param("contactName", "Иван")).andExpect(status().isBadRequest());
        verifyNoInteractions(transport);
    }

    @Test
    void ownedInlineImageAppearsInBodyAndCannotBeFetchedAsArbitraryFile() throws Exception {
        var batch = inlineBatch();
        when(mail.get(id)).thenReturn(batch);
        byte[] body = new byte[]{1, 2, 3};
        when(mail.download(id, 1)).thenReturn(new MailTransport.Attachment("Открытка.png", "image/png", body,
                UniversalLetterComposer.INLINE_CID));
        String path = ROOT + "/" + id;
        var page = mvc.perform(get(path).with(user(USER))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains("src=\"" + path + "/image/1\"", "Отдельный.png").doesNotContain("cid:engflow-inline-image",
                path + "/files/1");
        mvc.perform(get(path + "/image/1").with(user(USER))).andExpect(status().isOk())
                .andExpect(content().contentType("image/png")).andExpect(content().bytes(body))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(path + "/image/2").with(user(USER))).andExpect(status().isNotFound());
        verify(mail, never()).download(id, 2);
        var reused = mvc.perform(get(path + "/reuse").with(user(USER))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(reused).contains("name=\"retainInline\"", "Открытка.png", "{{image}}", "Отдельный.png");
        when(mail.get(id)).thenThrow(new AccessDeniedException("Недоступно"));
        mvc.perform(get(path + "/image/1").with(user("test-admin"))).andExpect(status().isForbidden());
        verifyNoInteractions(transport);
    }

    @Test
    void excelImportIsAvailableToOrdinaryUsersWithCsrfAndNeverPreparesMail() throws Exception {
        byte[] bytes;
        try (var workbook = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet();
            sheet.createRow(0).createCell(0).setCellValue("Email");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("import@example.test");
            workbook.write(output);
            bytes = output.toByteArray();
        }
        var file = new MockMultipartFile("file", "contacts.xlsx", "application/octet-stream", bytes);
        mvc.perform(multipart(ROOT + "/import-recipients").file(file).with(user(USER))).andExpect(status().isForbidden());
        var result = mvc.perform(multipart(ROOT + "/import-recipients").file(file).with(user(USER)).with(csrf()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(result).contains("import@example.test", "addresses", "duplicates");
        verifyNoInteractions(mail, transport);
    }

}
