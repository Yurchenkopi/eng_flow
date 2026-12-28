package ru.yurch.engflow.controller;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.model.AppUser;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.service.SystemBackupService;
import ru.yurch.engflow.service.SystemMaintenanceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(
        properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_system_settings;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class SystemSettingsMvcTest {

    private static final String BASE = "/system-settings";
    private static final String ADMIN = "test-admin";
    @Autowired
    private WebApplicationContext context;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private EntityManager em;
    @Autowired
    private JdbcTemplate jdbc;
    @MockitoBean
    private SystemMaintenanceService maintenance;
    @MockitoBean
    private SystemBackupService backups;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void onlyAdminCanReachLinksAndRoutesAndEveryWriteRequiresCsrf() throws Exception {
        var mutations = List.of("/units", "/units/1", "/units/1/delete", "/backups/create", "/maintenance/clear");
        for (var role : List.of(UserRole.USER, UserRole.ACCOUNTANT, UserRole.LEAD_ENGINEER)) {
            String name = "settings-" + role.name();
            tx.executeWithoutResult(status -> {
                AppUser actor = new AppUser();
                actor.setUsername(name);
                actor.setFullName(name);
                actor.setPasswordHash("unused");
                actor.setRoles(Set.of(role));
                em.persist(actor);
            });
            var login = user(name).roles(role.name());
            mvc.perform(get("/account/profile").with(login)).andExpect(status().isOk())
                    .andExpect(content().string(not(containsString("Настройки системы"))));
            for (String page : List.of("", "/units", "/backups", "/maintenance")) {
                mvc.perform(get(BASE + page).with(login)).andExpect(status().isForbidden());
            }
            for (String endpoint : mutations) {
                mvc.perform(post(BASE + endpoint).with(login).with(csrf())).andExpect(status().isForbidden());
            }
        }
        var admin = user(ADMIN).roles("ADMIN");
        for (String endpoint : mutations) {
            mvc.perform(post(BASE + endpoint).with(admin)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/account/profile").with(admin)).andExpect(content().string(containsString("Настройки системы")));
        verify(maintenance, never()).clean(anyString(), anyString(), anyList());
        verify(backups, never()).create();
    }

    @Test
    void viewsShowFactsButDoNotRunMaintenanceOrWriteBackups() throws Exception {
        var admin = user(ADMIN).roles("ADMIN");
        when(backups.configurationStatus()).thenReturn("Готово к резервному копированию");
        when(backups.list()).thenReturn(List.of(new SystemBackupService.Entry("copy-test", Instant.now(), 2048L, "SUCCESS")));
        when(maintenance.preview()).thenReturn(List.of(new SystemMaintenanceService.CountRow("projects", "Проекты", 37L)));
        when(maintenance.history()).thenReturn(List.of());
        mvc.perform(get(BASE).with(admin)).andExpect(redirectedUrl(BASE + "/units"));
        mvc.perform(get(BASE + "/units").param("add", "true").with(admin))
                .andExpect(status().isOk()).andExpect(content().string(containsString("Новая единица")));
        mvc.perform(get(BASE + "/backups").with(admin)).andExpect(status().isOk())
                .andExpect(content().string(containsString("copy-test"))).andExpect(content().string(containsString("2,0 КиБ")));
        mvc.perform(get(BASE + "/maintenance").with(admin)).andExpect(status().isOk()).andExpect(content().string(containsString("37")))
                .andExpect(content().string(containsString("name=\"password\""))).andExpect(content().string(containsString("УДАЛИТЬ")));
        verify(maintenance, never()).clean(anyString(), anyString(), anyList());
        verify(backups, never()).create();
    }

    @Test
    void manualBackupRequiresExplicitPostAndReportsBackendFailureWithoutAFalseSuccess() throws Exception {
        var admin = user(ADMIN).roles("ADMIN");
        when(backups.create()).thenReturn(new SystemBackupService.Entry("copy-test", Instant.now(), 1024, "SUCCESS"))
                .thenThrow(new IllegalStateException("Нет доступа к каталогу."));
        mvc.perform(post(BASE + "/backups/create").with(admin).with(csrf()))
                .andExpect(redirectedUrl(BASE + "/backups")).andExpect(flash().attributeExists("successMessage"));
        mvc.perform(post(BASE + "/backups/create").with(admin).with(csrf())).andExpect(redirectedUrl(BASE + "/backups"))
                .andExpect(flash().attribute("errorMessage", "Нет доступа к каталогу."))
                .andExpect(flash().attributeCount(1));
    }

    @Test
    void unitAcceptsCommaAndSupportsDeactivationWithoutDeletion() throws Exception {
        var admin = user(ADMIN).roles("ADMIN");
        mvc.perform(post(BASE + "/units").with(admin).with(csrf()).param("name", "п.").param("fullName", "Пара")
                .param("step", "0,125").param("active", "true")).andExpect(redirectedUrl(BASE + "/units"))
                .andExpect(flash().attributeExists("successMessage"));
        Long id = jdbc.queryForObject("select id from measurement_units where name='п.'", Long.class);
        mvc.perform(get(BASE + "/units").param("edit", String.valueOf(id)).with(admin)).andExpect(status().isOk())
                .andExpect(content().string(containsString("0,125"))).andExpect(content().string(containsString("Удалить единицу")));
        mvc.perform(post(BASE + "/units/" + id).with(admin).with(csrf()).param("name", "п.").param("fullName", "Пара")
                .param("step", "0,125")).andExpect(flash().attributeExists("successMessage"));
        assertThat(jdbc.queryForObject("select active from measurement_units where id=?", Boolean.class, id)).isFalse();
        mvc.perform(post(BASE + "/units/" + id + "/delete").with(admin).with(csrf())).andExpect(flash().attributeExists("successMessage"));
    }

    @Test
    void failureDoesNotEchoTheSubmittedPasswordOrPutItInFlashOrRedirect() throws Exception {
        String secret = "sample-secret-for-isolated-test";
        var admin = user(ADMIN).roles("ADMIN");
        mvc.perform(post(BASE + "/maintenance/clear").with(admin).with(csrf()).param("password", secret).param("confirmation", "УДАЛИТЬ"))
                .andExpect(flash().attributeExists("errorMessage"));
        verify(maintenance, never()).clean(anyString(), anyString(), anyList());
        var session = new MockHttpSession();
        var preview = mvc.perform(get(BASE + "/maintenance").session(session).with(admin)).andExpect(status().isOk()).andReturn();
        String token = (String) preview.getModelAndView().getModel().get("reviewToken");
        when(maintenance.clean(eq(secret), eq("УДАЛИТЬ"), anyList())).thenThrow(new IllegalArgumentException("Пароль не подтверждён"));
        var result = mvc.perform(post(BASE + "/maintenance/clear").with(admin).with(csrf()).session(session)
                .param("reviewToken", token).param("password", secret).param("confirmation", "УДАЛИТЬ"))
                .andExpect(redirectedUrl(BASE + "/maintenance"))
                .andExpect(flash().attribute("errorMessage", "Пароль не подтверждён")).andReturn();
        assertThat(result.getFlashMap().toString()).doesNotContain(secret);
        assertThat(result.getResponse().getContentAsString()).doesNotContain(secret);
        mvc.perform(post(BASE + "/maintenance/clear").with(admin).with(csrf()).session(session)
                .param("reviewToken", token).param("password", secret).param("confirmation", "УДАЛИТЬ"))
                .andExpect(flash().attribute("errorMessage", containsString("устарело")));
        verify(maintenance).clean(eq(secret), eq("УДАЛИТЬ"), anyList());
    }
}
