package ru.yurch.engflow.mail;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
        properties = {
                "spring.datasource.url=jdbc:h2:mem:engflow_mail_account_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
                "engflow.mail.profiles.office.title=Office",
                "engflow.mail.profiles.office.smtp-host=smtp.example.test",
                "engflow.mail.profiles.office.smtp-port=587",
                "engflow.mail.profiles.office.smtp-security=STARTTLS",
                "engflow.mail.profiles.office.imap-host=imap.example.test",
                "engflow.mail.profiles.office.imap-port=993",
                "engflow.mail.profiles.office.imap-security=TLS"})
@ActiveProfiles("test")
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class MailAccountIntegrationTest {

    private static final String ACTOR = "mail-self";
    private static final String ADDRESS = "engineer@example.test";
    private static final String SECRET = "test-only-" + UUID.randomUUID();
    private static final String KEY = generateKey();
    @Autowired
    private WebApplicationContext context;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MailSecretBox box;
    @MockitoBean
    private MailTransport transport;
    private MockMvc mvc;

    private static String generateKey() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        return Base64.getEncoder().encodeToString(raw);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("engflow.mail.encryption-key", () -> KEY);
    }

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        jdbc.update("""
                insert into app_users(username,password_hash,full_name,enabled,security_version,created_at,updated_at)
                values (?,'unused','Account owner',true,0,current_timestamp,current_timestamp)
                """, ACTOR);
        jdbc.update("insert into app_user_roles(app_user_id,role) select id,'USER' from app_users where username=?", ACTOR);
    }

    private MockHttpServletRequestBuilder form(String provider, String address, String secret) {
        return post("/account/mail").with(user(ACTOR)).with(csrf()).param("provider", provider).param("email", address)
                .param("senderName", "Инженер").param("password", secret).param("saveSent", "true");
    }

    private void save() throws Exception {
        mvc.perform(form("yandex", ADDRESS, SECRET)).andExpect(redirectedUrl("/account/mail"))
                .andExpect(flash().attributeExists("successMessage"));
    }

    private String secret() {
        return jdbc.queryForObject("select password_ciphertext from mail_accounts", String.class);
    }

    @Test
    void settingsSurviveWithoutExposingOrEchoingPasswords(CapturedOutput output) throws Exception {
        save();
        String ciphertext = secret();
        long owner = jdbc.queryForObject("select user_id from mail_accounts", Long.class);
        assertThat(ciphertext).startsWith("v1:").doesNotContain(SECRET);
        assertThat(box.open(owner, ciphertext)).isEqualTo(SECRET);
        assertThatThrownBy(() -> box.open(owner + 1, ciphertext)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new MailAccountService.Credentials(null, SECRET).toString()).doesNotContain(SECRET);
        var page = mvc.perform(get("/account/mail").with(user(ACTOR))).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(page.getContentAsString(StandardCharsets.UTF_8)).contains("Пароль сохранён", ADDRESS, "Почтовый аккаунт", "Мои подписи")
                .doesNotContain(SECRET, ciphertext, KEY, "/admin/rfq-templates");
        mvc.perform(form("yandex", ADDRESS, "")).andExpect(flash().attributeExists("successMessage"));
        assertThat(secret()).isEqualTo(ciphertext);
        mvc.perform(form("yandex", ADDRESS, SECRET)).andExpect(flash().attributeExists("successMessage"));
        assertThat(secret()).isNotEqualTo(ciphertext);
        String changed = SECRET + "-replacement";
        mvc.perform(form("yandex", ADDRESS, changed)).andExpect(flash().attributeExists("successMessage"));
        assertThat(box.open(owner, secret())).isEqualTo(changed);
        assertThat(output.getAll()).doesNotContain(SECRET, KEY);
        verifyNoInteractions(transport);
    }

    @Test
    void trustedProfilesOnlyAndPasswordCannotFollowChangedIdentityOrServers() throws Exception {
        mvc.perform(form("yandex", ADDRESS, SECRET).param("smtpHost", "untrusted.test").param("smtpSecurity", "NONE"))
                .andExpect(flash().attributeExists("successMessage"));
        assertThat(jdbc.queryForObject("select smtp_host from mail_accounts", String.class)).isEqualTo("smtp.yandex.ru");
        mvc.perform(form("invalid", ADDRESS, "")).andExpect(flash().attributeExists("errorMessage"));
        mvc.perform(form("office", ADDRESS, "")).andExpect(flash().attributeExists("errorMessage"));
        mvc.perform(form("yandex", "new@example.test", "")).andExpect(flash().attributeExists("errorMessage"));
        mvc.perform(form("office", ADDRESS, SECRET)).andExpect(flash().attributeExists("successMessage"));
        assertThat(jdbc.queryForObject("select smtp_security from mail_accounts", String.class)).isEqualTo("STARTTLS");
        jdbc.update("update mail_accounts set smtp_host='old.example.test'");
        mvc.perform(post("/account/mail/check").with(user(ACTOR)).with(csrf())).andExpect(flash().attributeExists("errorMessage"));
        verifyNoInteractions(transport);
    }

    @Test
    void serverScopesAccountToCurrentActorAndRejectsCsrf() throws Exception {
        save();
        long owner = jdbc.queryForObject("select user_id from mail_accounts", Long.class);
        String adminPage = mvc.perform(get("/account/mail").with(user("test-admin")).param("userId", Long.toString(owner)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(adminPage).contains("Аккаунт не настроен").doesNotContain(ADDRESS, SECRET);
        mvc.perform(post("/account/mail/disconnect").with(user("test-admin")).with(csrf()).param("userId", Long.toString(owner)))
                .andExpect(redirectedUrl("/account/mail"));
        mvc.perform(post("/account/mail/disconnect").with(user(ACTOR))).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from mail_accounts", Integer.class)).isEqualTo(1);
        mvc.perform(post("/account/mail/disconnect").with(user(ACTOR)).with(csrf())).andExpect(redirectedUrl("/account/mail"));
        assertThat(jdbc.queryForObject("select count(*) from mail_accounts", Integer.class)).isZero();
        verifyNoInteractions(transport);
    }

    @Test
    void checkIsNotSendAndTestRequiresExplicitSingleUseAction() throws Exception {
        save();
        var session = new MockHttpSession();
        var result = mvc.perform(get("/account/mail").with(user(ACTOR)).session(session)).andExpect(status().isOk()).andReturn();
        String token = (String) result.getModelAndView().getModel().get("testToken");
        mvc.perform(post("/account/mail/check").with(user(ACTOR)).with(csrf())).andExpect(flash().attributeExists("successMessage"));
        verify(transport).check(any());
        verify(transport, never()).send(any(), any());
        var mime = new MailTransport.Prepared("<test@example.test>", new byte[]{1});
        when(transport.prepare(any(), any())).thenReturn(mime);
        when(transport.captureSentMarker(any())).thenReturn(new MailTransport.MarkerResult(
                new MailTransport.CopyMarker("Sent", 1, 10001, "a".repeat(64)), null));
        when(transport.send(any(), any())).thenReturn(new MailTransport.SmtpResult(MailTransport.SmtpStatus.SENT, null));
        when(transport.saveCopy(any(), any(), any())).thenReturn(new MailTransport.CopyResult(MailTransport.CopyStatus.SAVED, null));
        mvc.perform(post("/account/mail/test").with(user(ACTOR)).with(csrf()).session(session).param("token", token))
                .andExpect(flash().attributeExists("successMessage"));
        mvc.perform(post("/account/mail/test").with(user(ACTOR)).with(csrf()).session(session).param("token", token))
                .andExpect(flash().attributeExists("errorMessage"));
        verify(transport, times(1)).send(any(), any());
        verify(transport, times(1)).saveCopy(any(), any(), any());
    }

    @Test
    void testMessageReportsCopyFailureOrDisabledSettingSeparatelyFromSmtp() throws Exception {
        save();
        var mime = new MailTransport.Prepared("<test@example.test>", new byte[]{1});
        when(transport.prepare(any(), any())).thenReturn(mime);
        when(transport.captureSentMarker(any())).thenReturn(new MailTransport.MarkerResult(
                new MailTransport.CopyMarker("Sent", 1, 10001, "a".repeat(64)), null));
        when(transport.send(any(), any())).thenReturn(new MailTransport.SmtpResult(MailTransport.SmtpStatus.SENT, null));
        String diagnostic = "IMAP: истекло время ожидания ответа сервера (порт 993).";
        when(transport.saveCopy(any(), any(), any())).thenReturn(new MailTransport.CopyResult(MailTransport.CopyStatus.ERROR, diagnostic));
        var session = new MockHttpSession();
        var view = mvc.perform(get("/account/mail").with(user(ACTOR)).session(session)).andReturn();
        String token = (String) view.getModelAndView().getModel().get("testToken");
        var first = mvc.perform(post("/account/mail/test").with(user(ACTOR)).with(csrf()).session(session).param("token", token))
                .andReturn();
        assertThat((String) first.getFlashMap().get("errorMessage")).contains("принято SMTP", "Копия не подтверждена", diagnostic);
        jdbc.update("update mail_accounts set save_sent=false");
        view = mvc.perform(get("/account/mail").with(user(ACTOR)).session(session)).andReturn();
        token = (String) view.getModelAndView().getModel().get("testToken");
        var second = mvc.perform(post("/account/mail/test").with(user(ACTOR)).with(csrf()).session(session).param("token", token))
                .andReturn();
        assertThat((String) second.getFlashMap().get("successMessage")).contains("принято SMTP", "отключено");
        verify(transport, times(1)).saveCopy(any(), any(), any());
    }

    @Test
    void preSmtpMarkerFailureStillSendsTestMailAndReportsCopySeparately() throws Exception {
        save();
        var mime = new MailTransport.Prepared("<test@example.test>", new byte[]{1});
        when(transport.prepare(any(), any())).thenReturn(mime);
        when(transport.captureSentMarker(any())).thenReturn(new MailTransport.MarkerResult(null, "IMAP marker unavailable"));
        when(transport.send(any(), any())).thenReturn(new MailTransport.SmtpResult(MailTransport.SmtpStatus.SENT, null));
        var session = new MockHttpSession();
        var view = mvc.perform(get("/account/mail").with(user(ACTOR)).session(session)).andReturn();
        String token = (String) view.getModelAndView().getModel().get("testToken");
        var result = mvc.perform(post("/account/mail/test").with(user(ACTOR)).with(csrf()).session(session).param("token", token))
                .andReturn();
        assertThat((String) result.getFlashMap().get("errorMessage")).contains("принято SMTP", "IMAP marker unavailable");
        verify(transport, times(1)).send(any(), any());
        verify(transport, never()).saveCopy(any(), any(), any());
    }

    @Test
    void missingWrongOrDamagedKeyIsDiagnosedWithoutEchoingIt() {
        var env = new MockEnvironment();
        var safe = new MailSecretBox(env);
        assertThat(safe.keyProblem()).contains("ENGFLOW_MAIL_ENCRYPTION_KEY");
        env.setProperty("engflow.mail.encryption-key", SECRET);
        assertThat(safe.keyProblem()).contains("Base64").doesNotContain(SECRET);
        env.setProperty("engflow.mail.encryption-key", generateKey());
        String sealed = box.seal(5, SECRET);
        assertThatThrownBy(() -> safe.open(5, sealed)).hasMessageContaining("Проверьте ключ").hasMessageNotContaining(SECRET);
        assertThatThrownBy(() -> box.open(5, "invalid")).isInstanceOf(IllegalArgumentException.class);
    }
}
