package ru.yurch.engflow.controller;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;
import ru.yurch.engflow.repository.ProjectItemAllocationRepository;
import ru.yurch.engflow.repository.LaserCuttingItemRepository;
import ru.yurch.engflow.service.LaserCuttingService;
import ru.yurch.engflow.service.OrganizationService;
import ru.yurch.engflow.service.TransferActService;
import ru.yurch.engflow.service.TransferActExportService;

import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

class TransferActControllerMvcTest {

    private TransferActService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(TransferActService.class);
        LaserCuttingService laserCutting = mock(LaserCuttingService.class);
        when(laserCutting.findItemsByProject(any())).thenReturn(List.of());
        mvc = MockMvcBuilders.standaloneSetup(
                new TransferActController(service, mock(ProjectItemAllocationRepository.class),
                        mock(LaserCuttingItemRepository.class), laserCutting, mock(OrganizationService.class),
                        mock(TransferActExportService.class)))
                .build();
    }

    @Test
    void createFormHasTodayInBackingObject() throws Exception {
        TransferAct act = formAct(LocalDate.now());
        when(service.prepare(1L, List.of(2L), null, null)).thenReturn(act);
        when(service.remaining(any(), any())).thenReturn(BigDecimal.ONE);
        mvc.perform(get("/transfer-acts/new").param("projectId", "1").param("allocationIds", "2")).andExpect(status().isOk())
                .andExpect(view().name("transfer-acts/form"))
                .andExpect(model().attribute("transferAct", hasProperty("actDate", is(LocalDate.now()))));
    }

    @Test
    void editFormKeepsSavedDraftDate() throws Exception {
        LocalDate saved = LocalDate.of(2024, 4, 15);
        TransferAct act = formAct(saved);
        act.setId(9L);
        when(service.findById(9L)).thenReturn(act);
        when(service.remaining(any(), any())).thenReturn(BigDecimal.ONE);
        mvc.perform(get("/transfer-acts/9/edit")).andExpect(status().isOk())
                .andExpect(model().attribute("transferAct", hasProperty("actDate", is(saved))));
    }

    @Test
    void removeItemCallsServiceAndReturnsToAct() throws Exception {
        mvc.perform(post("/transfer-acts/9/items/4/delete")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transfer-acts/9"));

        verify(service).removeItem(9L, 4L);
    }

    @Test
    void removeSelectedItemsCallsServiceAndReturnsToAct() throws Exception {
        mvc.perform(post("/transfer-acts/9/items/delete-selected")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .param("itemIds", "4", "5"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transfer-acts/9"));

        verify(service).removeItems(9L, List.of(4L, 5L));
    }

    @Test
    void cancelFinalizeReturnsActToDraft() throws Exception {
        mvc.perform(post("/transfer-acts/9/finalize/cancel")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/transfer-acts/9"));

        verify(service).reopen(9L);
    }

    private TransferAct formAct(LocalDate date) {
        Project project = new Project();
        project.setId(1L);
        project.setDesignation("ИТ1");
        project.setName("Проект");
        CatalogItem catalog = new CatalogItem();
        catalog.setName("Изделие");
        ProjectItem item = new ProjectItem();
        item.setCatalogItem(catalog);
        ProjectItemAllocation allocation = new ProjectItemAllocation();
        allocation.setId(2L);
        allocation.setProjectItem(item);
        allocation.setQuantity(BigDecimal.ONE);
        TransferActItem line = new TransferActItem();
        line.setProjectItemAllocation(allocation);
        line.setQuantity(BigDecimal.ONE);
        TransferAct act = new TransferAct();
        act.setActDate(date);
        act.setProject(project);
        act.getItems().add(line);
        return act;
    }
}
