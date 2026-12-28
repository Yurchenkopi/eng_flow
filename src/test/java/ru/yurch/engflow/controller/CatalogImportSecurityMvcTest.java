package ru.yurch.engflow.controller;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.io.ByteArrayOutputStream;
import java.util.Set;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.model.AppUser;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.repository.CatalogItemRepository;
import ru.yurch.engflow.repository.OrganizationRepository;
import ru.yurch.engflow.service.CatalogImportService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(
        properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_import_security;"
                + "MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class CatalogImportSecurityMvcTest {

    private static final String PATH = "/catalog-items/import";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private CatalogItemRepository catalog;
    @Autowired
    private OrganizationRepository organizations;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private JdbcTemplate jdbc;
    @PersistenceContext
    private EntityManager em;

    @Test
    void importPermissionsAndCsrfProtectEveryMutation() throws Exception {
        createAccount("import-lead", UserRole.LEAD_ENGINEER);
        createAccount("import-user", UserRole.USER);
        createAccount("import-accountant", UserRole.ACCOUNTANT);
        var mvc = mvc();
        long itemCount = catalog.count();
        long organizationCount = organizations.count();
        for (String username : new String[]{"import-lead", "import-user", "import-accountant"}) {
            mvc.perform(get(PATH).with(user(username))).andExpect(status().isForbidden());
            mvc.perform(get(PATH + "/history/1").with(user(username))).andExpect(status().isForbidden());
            mvc.perform(multipart(PATH).file(workbook()).with(user(username)).with(csrf()))
                    .andExpect(status().isForbidden());
            mvc.perform(post(PATH + "/confirm").with(user(username)).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"forged\",\"confirmed\":true,\"decisions\":[]}"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get(PATH).with(user("test-admin").roles("ADMIN"))).andExpect(status().isOk());
        mvc.perform(multipart(PATH).file(workbook()).with(user("test-admin").roles("ADMIN")))
                .andExpect(status().isForbidden());
        mvc.perform(post(PATH + "/confirm").with(user("test-admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"forged\",\"confirmed\":true,\"decisions\":[]}"))
                .andExpect(status().isForbidden());
        assertThat(catalog.count()).isEqualTo(itemCount);
        assertThat(organizations.count()).isEqualTo(organizationCount);
    }

    @Test
    void previewCancelAndTokenReplayAreBoundToOneSessionAndActor() throws Exception {
        createAccount("import-other-admin", UserRole.ADMIN);
        var mvc = mvc();
        long itemCount = catalog.count();
        long organizationCount = organizations.count();
        var upload = mvc.perform(multipart(PATH).file(workbook()).with(user("test-admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) upload.getRequest().getSession(false);
        var token = upload.getModelAndView().getModel().get("token").toString();
        mvc.perform(get(PATH + "/preview").param("token", token).session(session).with(user("test-admin").roles("ADMIN")))
                .andExpect(status().isConflict());
        var mapping = mvc.perform(post(PATH + "/mapping").session(session).with(user("test-admin").roles("ADMIN")).with(csrf())
                .param("token", token).param("headerRow", "1").param("designation", "1").param("name", "2")
                .param("quantity", "0").param("supplier", "3").param("remember", "0"))
                .andExpect(status().is3xxRedirection()).andReturn();
        String redirect = mapping.getResponse().getRedirectedUrl();
        assertThat(redirect).startsWith(PATH + "/preview?token=");
        String previewToken = redirect.substring(redirect.indexOf('=') + 1);
        assertThat(previewToken).isNotEqualTo(token);
        mvc.perform(get(PATH + "/preview").param("token", previewToken).session(session).with(user("test-admin").roles("ADMIN")))
                .andExpect(status().isOk());
        mvc.perform(get(PATH + "/preview").param("token", previewToken).session(new MockHttpSession())
                .with(user("test-admin").roles("ADMIN"))).andExpect(status().isConflict());
        mvc.perform(get(PATH + "/preview").param("token", previewToken).session(session)
                .with(user("import-other-admin").roles("ADMIN"))).andExpect(status().isConflict());
        assertThat(catalog.count()).isEqualTo(itemCount);
        assertThat(organizations.count()).isEqualTo(organizationCount);
        mvc.perform(post(PATH + "/cancel").param("token", previewToken).session(session)
                .with(user("test-admin").roles("ADMIN")).with(csrf())).andExpect(status().is3xxRedirection());
        mvc.perform(post(PATH + "/confirm").session(session).with(user("test-admin").roles("ADMIN")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + previewToken + "\",\"confirmed\":true,\"decisions\":[]}"))
                .andExpect(status().isConflict());
        assertThat(catalog.count()).isEqualTo(itemCount);
        assertThat(organizations.count()).isEqualTo(organizationCount);
    }

    @Test
    void successfulConfirmationConsumesTokenAndPreservesJournal() throws Exception {
        var mvc = mvc();
        long itemCount = catalog.count();
        long organizationCount = organizations.count();
        long runs = jdbc.queryForObject("select count(*) from catalog_import_runs", Long.class);
        var upload = mvc.perform(multipart(PATH).file(workbook()).with(user("test-admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) upload.getRequest().getSession(false);
        var token = upload.getModelAndView().getModel().get("token").toString();
        var mapping = mvc.perform(post(PATH + "/mapping").session(session).with(user("test-admin").roles("ADMIN")).with(csrf())
                .param("token", token).param("headerRow", "1").param("designation", "1").param("name", "2")
                .param("quantity", "0").param("supplier", "3"))
                .andExpect(status().is3xxRedirection()).andReturn();
        String redirect = mapping.getResponse().getRedirectedUrl();
        String previewToken = redirect.substring(redirect.indexOf('=') + 1);
        var rendered = mvc.perform(get(PATH + "/preview").param("token", previewToken).session(session)
                .with(user("test-admin").roles("ADMIN"))).andExpect(status().isOk()).andReturn();
        var preview = (CatalogImportService.Preview) rendered.getModelAndView().getModel().get("preview");
        var group = preview.groups().getFirst();
        assertThat(catalog.count()).isEqualTo(itemCount);
        assertThat(organizations.count()).isEqualTo(organizationCount);
        String payload = """
                {"token":"%s","confirmed":true,"decisions":[{"key":"%s","selected":true,"action":"CREATE",
                 "designation":"SEC-IMPORT-1","name":"Проверка","unitId":%d,"confirmed":true,
                 "suppliers":[{"sourceName":"Тестовая организация","name":"Тестовая организация",
                 "action":"CREATE","rememberAlias":false}]}]}
                """.formatted(previewToken, group.key(), group.unitId());
        mvc.perform(post(PATH + "/confirm").session(session).with(user("test-admin").roles("ADMIN")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isOk());
        assertThat(catalog.count()).isEqualTo(itemCount + 1);
        assertThat(organizations.count()).isEqualTo(organizationCount + 1);
        assertThat(jdbc.queryForObject("select count(*) from catalog_import_runs", Long.class)).isEqualTo(runs + 1);
        mvc.perform(post(PATH + "/confirm").session(session).with(user("test-admin").roles("ADMIN")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isConflict());
        assertThat(catalog.count()).isEqualTo(itemCount + 1);
        assertThat(jdbc.queryForObject("select count(*) from catalog_import_runs", Long.class)).isEqualTo(runs + 1);
    }

    private MockMvc mvc() {
        return MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private void createAccount(String username, UserRole role) {
        tx.executeWithoutResult(status -> {
            AppUser account = new AppUser();
            account.setUsername(username);
            account.setFullName(username);
            account.setPasswordHash("unused");
            account.setRoles(Set.of(role));
            em.persist(account);
        });
    }

    private MockMultipartFile workbook() throws Exception {
        try (var wb = new XSSFWorkbook(); var bytes = new ByteArrayOutputStream()) {
            var sheet = wb.createSheet("Перечень позиций");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("Обозначение");
            header.createCell(1).setCellValue("Наименование");
            header.createCell(2).setCellValue("Поставщик");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("SEC-IMPORT-1");
            row.createCell(1).setCellValue("Проверка");
            row.createCell(2).setCellValue("Тестовая организация");
            wb.write(bytes);
            return new MockMultipartFile("files", "test.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes.toByteArray());
        }
    }
}
