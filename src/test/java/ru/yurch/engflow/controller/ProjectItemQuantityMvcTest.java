package ru.yurch.engflow.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.repository.CatalogItemRepository;
import ru.yurch.engflow.repository.MeasurementUnitRepository;
import ru.yurch.engflow.repository.ProjectItemRepository;
import ru.yurch.engflow.repository.ProjectRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:eng_flow_ux;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
@WithMockUser(username = "test-admin", roles = "ADMIN")
class ProjectItemQuantityMvcTest {

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private CatalogItemRepository catalog;
    @Autowired
    private MeasurementUnitRepository units;
    @Autowired
    private ProjectRepository projects;
    @Autowired
    private ProjectItemRepository items;

    @Test
    void firstSelectionAndRejectedSubmissionUseTheCatalogUnit() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        Project project = new Project();
        project.setName("Проверка количества");
        project.setDesignation("QTY-HTTP");
        project = projects.save(project);
        CatalogItem product = new CatalogItem();
        product.setName("QTY-HTTP-CABLE");
        product.setMeasurementUnit(units.findByName("м").orElseThrow());
        product = catalog.save(product);
        String url = "/projects/" + project.getId() + "/items";
        mvc.perform(get("/catalog-items/search").param("query", product.getName()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].quantityStep").value("0.1"))
                .andExpect(jsonPath("$[0].unit").value("м"));
        var blank = mvc.perform(get(url + "/new")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(blank).containsPattern("<input[^>]*allocation-quantity[^>]*disabled");
        var rejected = mvc.perform(post(url).with(csrf())
                .param("catalogItem.id", product.getId().toString()).param("allocations[0].quantity", "0"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(rejected).containsPattern("<input[^>]*allocation-quantity[^>]*step=\"0[.]1\"");
        assertThat(items.findByProjectIdAndCatalogItemId(project.getId(), product.getId())).isEmpty();
    }
}
