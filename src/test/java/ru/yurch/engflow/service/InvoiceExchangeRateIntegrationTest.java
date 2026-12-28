package ru.yurch.engflow.service;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.TestContract;
import ru.yurch.engflow.model.Organization;
import ru.yurch.engflow.model.OrganizationRole;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.SupplierInvoice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@WithMockUser(username = "test-admin", roles = "ADMIN")
@TestPropertySource(
        properties = {
                "spring.datasource.url=jdbc:h2:mem:eng_flow_exchange;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
                "engflow.storage.root=target/test-storage-exchange"})
class InvoiceExchangeRateIntegrationTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 12);

    @Autowired
    EntityManager em;
    @Autowired
    JdbcTemplate db;
    @Autowired
    WebApplicationContext context;
    @Autowired
    SupplierInvoiceService invoices;
    @Autowired
    ProcurementService orders;
    private Procurement order;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        var project = new Project();
        project.setName("Exchange test project");
        project.setDesignation("EX-" + UUID.randomUUID().toString().substring(0, 8));
        em.persist(project);
        var supplier = new Organization();
        supplier.setName("Exchange test supplier");
        supplier.getRoles().add(OrganizationRole.SUPPLIER);
        em.persist(supplier);
        var draft = new Procurement();
        draft.setSupplier(supplier);
        draft.assignContract(TestContract.active(em, project));
        order = orders.create(project.getId(), draft);
        em.flush();
    }

    private String url() {
        return "/projects/" + order.getProject().getId() + "/procurements/" + order.getId() + "/invoices";
    }

    private SupplierInvoice value(String currency) {
        var invoice = new SupplierInvoice();
        invoice.setInvoiceDate(DATE);
        invoice.setInvoiceNumber("EXCHANGE");
        invoice.setCurrencyCode(currency);
        return invoice;
    }

    private SupplierInvoice create(SupplierInvoice value) {
        return invoices.create(order.getProject().getId(), order.getId(), value, null);
    }

    private SupplierInvoice reload(Long id) {
        em.flush();
        em.clear();
        return invoices.find(id);
    }

    @Test
    void ratesPersistAndDoNotAutomaticallyChangeOnHeaderEditAndCanBeExplicitlyCleared() {
        var original = value("usd");
        original.setExchangeRate(new BigDecimal("95.43812345"));
        original.setExchangeRateDate(DATE.minusDays(1));
        Long id = create(original).getId();
        var saved = reload(id);
        assertThat(saved.getExchangeRate()).isEqualByComparingTo("95.43812345");
        assertThat(saved.getExchangeRateDate()).isEqualTo(DATE.minusDays(1));
        var unrelatedUpdate = value("USD");
        unrelatedUpdate.setInvoiceDate(DATE.plusDays(5));
        invoices.update(id, unrelatedUpdate, null);
        assertThat(reload(id).getExchangeRate()).isEqualByComparingTo("95.43812345");
        assertThat(reload(id).getExchangeRateDate()).isEqualTo(DATE.minusDays(1));
        var clear = value("USD");
        clear.setExchangeRate(null);
        clear.setExchangeRateDate(null);
        invoices.update(id, clear, null);
        assertThat(reload(id).getExchangeRate()).isNull();
        assertThat(reload(id).getExchangeRateDate()).isNull();
        var rub = value("RUB");
        rub.setExchangeRate(BigDecimal.TEN);
        rub.setExchangeRateDate(DATE);
        invoices.update(id, rub, null);
        assertThat(reload(id).getExchangeRate()).isNull();
        assertThat(reload(id).getExchangeRateDate()).isNull();
    }

    @Test
    void migrationRejectsInvalidPairsAndLeavesLegacyForeignRatesUnknown() {
        Long id = create(value("EUR")).getId();
        assertThat(reload(id).getExchangeRate()).isNull();
        assertThatThrownBy(() -> db.update("update supplier_invoices set exchange_rate=0,exchange_rate_date=? where id=?",
                DATE, id)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void incompleteOrInvalidRatesAreRejectedWithoutSilentlyRounding() {
        for (String invalid : java.util.List.of("0", "-1", "99.000000001", "1000000000000")) {
            var invoice = value("USD");
            invoice.setExchangeRate(new BigDecimal(invalid));
            invoice.setExchangeRateDate(DATE);
            assertThatThrownBy(() -> create(invoice)).isInstanceOf(IllegalArgumentException.class).hasMessageMatching("(?iu).*курс.*");
        }
        var missingDate = value("CNY");
        missingDate.setExchangeRate(BigDecimal.ONE);
        assertThatThrownBy(() -> create(missingDate)).hasMessageContaining("дату курса");
        var missingRate = value("USD");
        missingRate.setExchangeRateDate(DATE);
        assertThatThrownBy(() -> create(missingRate)).hasMessageContaining("курс");
    }

    @Test
    void helperReturnsExactRublesOrNullWithoutRoundingNativeValue() {
        var nativeValue = new BigDecimal("42.52");
        assertThat(CurrencySupport.rubleEquivalent("RUB", nativeValue, null)).isEqualByComparingTo(nativeValue);
        assertThat(CurrencySupport.rubleEquivalent("CNY", nativeValue, new BigDecimal("12.34"))).isEqualByComparingTo("524.6968");
        assertThat(CurrencySupport.rubleEquivalent("USD", nativeValue, null)).isNull();
        assertThat(CurrencySupport.rubleEquivalent("USD", nativeValue, BigDecimal.ZERO)).isNull();
        assertThat(CurrencySupport.rubleEquivalent("USD", null, BigDecimal.TEN)).isNull();
    }

    @Test
    void editorFormsBindRateAndDateAndDisplayStoredValuesInBothCards() throws Exception {
        mvc.perform(get(url() + "/new")).andExpect(status().isOk());
        var response = mvc.perform(post(url()).with(csrf())
                .param("invoiceNumber", "EXCHANGE-FORM").param("invoiceDate", DATE.toString()).param("currencyCode", "EUR")
                .param("exchangeRate", "103.45678012").param("exchangeRateDate", DATE.toString()))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        em.flush();
        Long id = db.queryForObject("select id from supplier_invoices where invoice_number='EXCHANGE-FORM'", Long.class);
        assertThat(response.getRedirectedUrl()).isEqualTo(url() + "/" + id);
        assertThat(reload(id).getExchangeRate()).isEqualByComparingTo("103.45678012");
        for (String base : java.util.List.of(url() + "/" + id, "/invoices/" + id)) {
            String form = mvc.perform(get(base + "/edit")).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(form).contains("name=\"exchangeRate\"", "103.45678012", "name=\"exchangeRateDate\"", DATE.toString());
            String card = mvc.perform(get(base)).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(card).contains("data-invoice-exchange-details", "103,45678012");
            mvc.perform(post(base).with(csrf())
                    .param("invoiceNumber", "EXCHANGE-EDIT").param("invoiceDate", DATE.toString()).param("currencyCode", "EUR")
                    .param("exchangeRate", "106.12").param("exchangeRateDate", DATE.plusDays(1).toString()))
                    .andExpect(status().is3xxRedirection());
            assertThat(reload(id).getExchangeRate()).isEqualByComparingTo("106.12");
            assertThat(reload(id).getExchangeRateDate()).isEqualTo(DATE.plusDays(1));
            mvc.perform(post(base).with(csrf())
                    .param("invoiceNumber", "EXCHANGE-EDIT").param("invoiceDate", DATE.toString()).param("currencyCode", "EUR")
                    .param("exchangeRate", "103.45678012").param("exchangeRateDate", DATE.toString()))
                    .andExpect(status().is3xxRedirection());
            reload(id);
        }
    }

    @Test
    void invalidInputShowsFriendlyFormInsteadOfBadRequest() throws Exception {
        String html = mvc.perform(post(url()).with(csrf())
                .param("invoiceNumber", "INVALID").param("invoiceDate", DATE.toString()).param("currencyCode", "EUR")
                .param("exchangeRate", "oops").param("exchangeRateDate", DATE.toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).contains("Проверьте реквизиты счёта", "Проверьте формат курса");
    }
}
