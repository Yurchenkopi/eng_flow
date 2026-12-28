package ru.yurch.engflow.controller;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.service.InvoiceLetterComposer;
import ru.yurch.engflow.service.InvoiceLetterComposer.Bill;
import ru.yurch.engflow.service.InvoiceLetterComposer.Composition;
import ru.yurch.engflow.service.InvoicePaymentMailService;
import ru.yurch.engflow.service.InvoicePaymentMailService.Snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:invoice_mail_ui;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@Transactional
class InvoicePaymentMailMvcTest {

    private static final String ADMIN = "test-admin";
    private static final String LEAD = "lead-mail53";
    private static final String USER = "user-mail53";
    private static final String SETTINGS = "/admin/accounting-recipients";
    private static final String BASE = "/invoices/payment-mail";
    private static final String ADDRESS = "desk@example.test";
    private static final List<Long> IDS = List.of(51L);
    @Autowired
    private WebApplicationContext context;
    @Autowired
    private JdbcTemplate db;
    @MockitoBean
    private InvoiceLetterComposer composer;
    @MockitoBean
    private InvoicePaymentMailService mail;
    @MockitoBean
    private MailAccountService accounts;
    @MockitoBean
    private MailTransport transport;
    private MockMvc mvc;

    @BeforeEach
    void init() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        actor(LEAD, "LEAD_ENGINEER");
        actor(USER, "USER");
    }

    private void actor(String login, String role) {
        db.update("""
                insert into app_users(username,password_hash,full_name,enabled,security_version,created_at,updated_at)
                values (?,'test only',?,true,0,current_timestamp,current_timestamp)
                """, login, login);
        db.update("insert into app_user_roles(app_user_id,role) select id,? from app_users where username=?", role, login);
    }

    @Test
    void sharedAddressSettingsAreAdminOnlyAndCsrfProtected() throws Exception {
        mvc.perform(get(SETTINGS).with(user(LEAD))).andExpect(status().isForbidden());
        mvc.perform(post(SETTINGS).with(user(USER)).with(csrf()).param("address", ADDRESS)).andExpect(status().isForbidden());
        mvc.perform(post(SETTINGS).with(user(ADMIN)).param("address", ADDRESS)).andExpect(status().isForbidden());
        mvc.perform(post(SETTINGS).with(user(ADMIN)).with(csrf()).param("address", ADDRESS).param("note", "Основной")
                .param("selectedByDefault", "true")).andExpect(redirectedUrl(SETTINGS));
        long id = db.queryForObject("select id from accounting_recipients where address=?", Long.class, ADDRESS);
        var page = mvc.perform(get(SETTINGS).with(user(ADMIN))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).containsPattern("(?s)Почтовый аккаунт.*Мои подписи.*Общие шаблоны писем.*Бухгалтерия")
                .contains("aria-current=\"page\">Бухгалтерия", ADDRESS);
        mvc.perform(post(SETTINGS).with(user(ADMIN)).with(csrf()).param("id", Long.toString(id))
                .param("address", "new@example.test")).andExpect(redirectedUrl(SETTINGS));
        assertThat(db.queryForObject("select address from accounting_recipients where id=?", String.class, id))
                .isEqualTo("new@example.test");
        mvc.perform(post(SETTINGS + "/" + id + "/delete").with(user(ADMIN)).with(csrf())).andExpect(redirectedUrl(SETTINGS));
        assertThat(db.queryForObject("select count(*) from accounting_recipients", Long.class)).isZero();
        verifyNoInteractions(transport);
    }

    @Test
    void multipleAddressesAndHeaderControlsAreRejectedInOneDirectoryEntry() throws Exception {
        mvc.perform(post(SETTINGS).with(user(ADMIN)).with(csrf()).param("address", "a@example.test, b@example.test"))
                .andExpect(flash().attributeExists("errorMessage"));
        mvc.perform(post(SETTINGS).with(user(ADMIN)).with(csrf()).param("address", "a@example.test\r\nBcc: other@example.test"))
                .andExpect(flash().attributeExists("errorMessage"));
        assertThat(db.queryForObject("select count(*) from accounting_recipients", Long.class)).isZero();
    }

    @Test
    void prepareDisplaysDefaultsAndOriginalWithoutAttemptingSend() throws Exception {
        db.update("insert into accounting_recipients(address,address_key,note,selected_by_default) values(?,?,?,true)", ADDRESS, ADDRESS,
                "Основной");
        var bill = new Bill(51, "Счёт № 51", "supplier.pdf", 1024, true, false);
        when(composer.compose(IDS)).thenReturn(new Composition("ИТ123 СЧЕТА", "", List.of(bill), List.of(7L)));
        when(accounts.currentSettings()).thenReturn(Optional.of(new MailAccountService.Settings(1, "test", "Инженер",
                "engineer@example.test", "login", "local", 1, "TLS", "local", 2, "TLS", true, null)));
        var page = mvc.perform(get(BASE + "/prepare").param("invoiceIds", "51").with(user(LEAD))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains(ADDRESS, "ИТ123 СЧЕТА", "supplier.pdf", "Без подписи", BASE + "/files/51", "engineer@example.test")
                .doesNotContain("Отправить в бухгалтерию");
        verifyNoInteractions(mail, transport);
    }

    @Test
    void multipleDefaultsArePrefilledAndChangingRecipientsDoesNotChangeDirectory() throws Exception {
        String second = "invoice-desk@example.test";
        String optional = "optional@example.test";
        String manual = "manual@example.test";
        mvc.perform(post(SETTINGS).with(user(ADMIN)).with(csrf()).param("address", ADDRESS)
                .param("selectedByDefault", "true")).andExpect(redirectedUrl(SETTINGS));
        mvc.perform(post(SETTINGS).with(user(ADMIN)).with(csrf()).param("address", second)
                .param("selectedByDefault", "true")).andExpect(redirectedUrl(SETTINGS));
        mvc.perform(post(SETTINGS).with(user(ADMIN)).with(csrf()).param("address", optional)).andExpect(redirectedUrl(SETTINGS));
        when(composer.compose(IDS)).thenReturn(new Composition("ИТ123 СЧЕТА", "",
                List.of(new Bill(51, "Счёт № 51", "supplier.pdf", 1024, true, false)), List.of(7L)));
        String defaults = ADDRESS + "\n" + second;
        mvc.perform(get(BASE + "/prepare").param("invoiceIds", "51").with(user(LEAD))).andExpect(status().isOk())
                .andExpect(model().attribute("recipientText", defaults));
        mvc.perform(post(BASE + "/revise").param("invoiceIds", "51").param("recipientText", manual)
                .with(user(LEAD)).with(csrf())).andExpect(status().isOk()).andExpect(model().attribute("recipientText", manual));
        mvc.perform(get(BASE + "/prepare").param("invoiceIds", "51").with(user(LEAD))).andExpect(status().isOk())
                .andExpect(model().attribute("recipientText", defaults));
        assertThat(db.queryForList("select address from accounting_recipients order by id", String.class))
                .containsExactly(ADDRESS, second, optional);
        verifyNoInteractions(mail, transport);
    }

    @Test
    void emptyDefaultsOfferAnAdminSettingsLinkOnlyToAdmin() throws Exception {
        when(composer.compose(IDS)).thenReturn(new Composition("ИТ123 СЧЕТА", "",
                List.of(new Bill(51, "Счёт № 51", "supplier.pdf", 1024, true, false)), List.of(7L)));
        var adminPage = mvc.perform(get(BASE + "/prepare").param("invoiceIds", "51").with(user(ADMIN))).andExpect(status().isOk())
                .andExpect(model().attribute("recipientText", "")).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(adminPage).contains(SETTINGS, "Адреса бухгалтерии по умолчанию не настроены");
        var engineerPage = mvc.perform(get(BASE + "/prepare").param("invoiceIds", "51").with(user(LEAD))).andExpect(status().isOk())
                .andExpect(model().attribute("recipientText", "")).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(engineerPage).contains("обратитесь к администратору").doesNotContain(SETTINGS);
        verifyNoInteractions(mail, transport);
    }

    @Test
    void previewShowsActualTableAndRequiresExplicitRepeatAndSend() throws Exception {
        long actor = db.queryForObject("select id from app_users where username=?", Long.class, LEAD);
        var bill = new Bill(51, "Счёт № 51", "supplier.pdf", 80, true, true);
        UUID id = UUID.randomUUID();
        var snap = new Snapshot(id, "engineer@example.test", ADDRESS, "Изменённая тема", "Строка", "<table><tr><td>4 шт.</td></tr></table>",
                List.of(bill), true, "NONE", "NONE", null, OffsetDateTime.now(), LEAD, actor);
        when(mail.preview(IDS, ADDRESS, "Изменённая тема", "Строка", 0L)).thenReturn(snap);
        var page = mvc.perform(post(BASE + "/preview").with(user(LEAD)).with(csrf()).param("invoiceIds", "51")
                .param("recipientText", ADDRESS).param("subject", "Изменённая тема").param("body", "Строка"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains("<td>4 шт.</td>", "Изменить письмо", "Изменённая тема", "confirmRepeat", id + "/send");
        verify(mail, never()).send(any(), anyBoolean());
        verify(mail, never()).retryCopy(any());
        verifyNoInteractions(transport);
    }

    @Test
    void genericUserCannotPostOrReadSharedAddresses() throws Exception {
        mvc.perform(post(BASE + "/preview").with(user(USER)).with(csrf()).param("invoiceIds", "51")).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/" + UUID.randomUUID() + "/send").with(user(USER)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(SETTINGS).with(user(USER))).andExpect(status().isForbidden());
        verifyNoInteractions(mail, transport);
    }
}
