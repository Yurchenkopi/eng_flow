package ru.yurch.engflow.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TemplateStructureTest {

    @Test
    void materialAndLaserEditorsUseFullWidthAndSelectionLists() throws IOException {
        assertThat(resource("templates/material-transfers/form.html"))
                .contains("form-card-full", "material-add-item", "remove-transfer-item", "availableProjectItems",
                        "max=${invoiceAvailable[allocation.supplierInvoiceLine.id]}", "Максимум по счету:");
        assertThat(resource("templates/material-transfers/list.html"))
                .contains("material-delete-selection", "data-select-all", "data-enable-selection");
        assertThat(resource("templates/laser-cutting/form.html"))
                .contains("form-card-full", "min=\"1\" step=\"1\"");
        assertThat(resource("templates/laser-cutting/list.html"))
                .contains("laser-delete-selection", "data-select-all", "data-enable-selection");
        assertThat(resource("templates/laser-cutting/details.html"))
                .contains("laser-act-check", "create-laser-act", "add-laser-to-act", "Создать новый акт",
                        "Добавить в существующий акт")
                .doesNotContain(">Создать акт</a>");
        assertThat(resource("templates/transfer-acts/details.html"))
                .contains("class=\"compact-add-panel act-add-panel\"", "<summary>+ Добавить позицию</summary>",
                        "class=\"act-add-options\"", "data-step=${source.projectItem.catalogItem.quantityStep}",
                        "configurationQuantity.step=step", "data-max=${configurationAvailable[source.id]}",
                        "передано ", "· подраздел: ", "· входит: ", "laserQuantity.max",
                        "/items/delete-selected", "act-item-delete-check", "Удалить строки", "finalize/cancel",
                        "Отменить отметку о передаче", "<th>Источник</th>")
                .doesNotContain("/items/{itemId}/delete", "Удалить позицию из акта?");
        assertThat(resource("templates/transfer-acts/form.html"))
                .contains("line.projectItemAllocation.projectItem.catalogItem.quantityStep");
        assertThat(resource("templates/transfer-acts/list.html")).contains("<main class=\"app-container-wide\">");
    }

    @Test
    void catalogAndProjectItemFormsUseFullContentWidth() throws IOException {
        assertThat(resource("templates/catalog-items/form.html")).contains("form-card-full");
        assertThat(resource("templates/project-items/form.html")).contains("form-card-full");
    }

    @Test
    void projectItemEditExplainsDesignationReplacementAndConfirmsMerge() throws IOException {
        assertThat(resource("templates/project-items/form.html"))
                .contains("Изменить обозначение изделия на:", "merge-warning", "window.confirm(message)")
                .contains("existing.exists&&!editing");
    }

    @Test
    void transferDetailCheckboxHasAssociatedLabel() throws IOException {
        String template = resource("templates/project-items/form.html");

        assertThat(template)
                .contains("th:id=\"${'allocation-detail-'+stat.index}\"")
                .contains("th:for=\"${'allocation-detail-'+stat.index}\"")
                .contains("Детализировать для передачи в цех")
                .contains("if(input.type==='checkbox'){input.checked=false}")
                .doesNotContain("input.value='';if(input.type==='checkbox')");
    }

    @Test
    void procurementListSupportsMultiSelectionDeletion() throws IOException {
        assertThat(resource("templates/procurements/list.html"))
                .contains("id=\"procurement-delete-selection\"")
                .contains("class=\"form-check-input procurement-delete-check\"")
                .contains("id=\"delete-procurements\"")
                .contains("delete-selected")
                .contains("disabled>Удалить");
    }

    @Test
    void projectListsShareNavigationAndSelectionControls() throws IOException {
        for (String page : new String[]{"project-items/configuration", "procurements/list", "transfer-acts/list"}) {
            assertThat(resource("templates/" + page + ".html"))
                    .contains("projectNavigation", "data-select-all", "data-confirm", "Удалить выбранные");
        }
        assertThat(resource("templates/project-items/form.html")).doesNotContain("/delete");
    }

    @Test
    void procurementDetailsUsesCompactEditorAndShowsInvoicesBeforeDeliveries() throws IOException {
        String template = resource("templates/procurements/details.html");

        assertThat(template)
                .contains("class=\"compact-add-panel\"", "<h2>Счета поставщика</h2>",
                        ">+ Добавить новый счет</a>", "class=\"record-actions mb-3\"", "class=\"btn btn-secondary\"")
                .doesNotContain(">+ Создать новый счет</a>");
        assertThat(template.indexOf("<h2>Счета поставщика</h2>"))
                .isLessThan(template.indexOf("supplier-deliveries/history :: history"));
        assertThat(template).contains("<th>Примечание</th>", "invoice.notes", "class=\"row-actions\"");
        assertThat(template).doesNotContain("<td class=\"table-actions");
    }

    @Test
    void invoiceLineFieldsOccupyMatchingTableColumns() throws IOException {
        String template = resource("templates/supplier-invoices/details.html");

        assertThat(template)
                .contains("Редактировать счет", "invoice-notes-col", "invoice-term-col", "invoice-actions-col",
                        "/lines/batch", "invoice-line-template", "data-add-all", "data-save", "Сохранить изменения")
                .doesNotContain("invoice-line-add", "/lines/{lineId}/delete", "<td colspan=\"4\">");
        assertThat(resource("templates/supplier-invoices/line-editor.html"))
                .contains("data-remaining=", "data-unit=", "· остаток ", "name=\"unitPrice\"", "data-error=\"quantity\"");
        assertThat(resource("static/js/invoice-editor.js"))
                .contains("quantity.value = remaining", "beforeunload", "revision:form.dataset.revision");
        assertThat(resource("templates/material-transfers/details.html"))
                .contains(">Скачать XLSX</a>")
                .doesNotContain("XLSX-снимок");
    }

    @Test
    void costFormIncludesAndRestoresSelectedConfigurationItems() throws IOException {
        assertThat(resource("templates/project-items/configuration.html"))
                .contains("id=\"configuration-cost\"", "type=\"checkbox\" form=\"configuration-cost\"",
                        "th:checked=\"${selectedCostItemIds!=null and #lists.contains(selectedCostItemIds,item.id)}\"",
                        "configuration-workflow-actions",
                        "configuration-workflow-buttons", "data-procurement-available");
        assertThat(resource("templates/project-items/operational.html")).contains("Добавить в акт", "Создать накладную")
                .doesNotContain("class=\"form-check-input material-item\"");
        assertThat(resource("static/js/calculated-configuration.js")).contains("fields(material, 'itemIds'",
                "dataset.procurementAvailable");
        assertThat(resource("static/js/table-actions.js"))
                .contains("form[data-confirm]:not([data-status-on]):not([data-status-off]),form[data-copy-selection]")
                .contains("const requiresSelection = Boolean(selector) || formBoxes.length > 0")
                .contains("requiresSelection && !boxes.length")
                .contains("form.dataset.confirm && !window.confirm(form.dataset.confirm)");
    }

    @Test
    void editFormsKeepDatesAndChildRowIdentity() throws IOException {
        assertThat(resource("templates/supplier-invoices/form.html"))
                .contains("th:field=\"*{invoiceDate}\"").doesNotContain("th:field=\"*{paymentSubmittedDate}\"");
        assertThat(resource("templates/supplier-deliveries/form.html"))
                .contains("th:field=\"*{receivedDate}\"", "*{revision}");
        assertThat(resource("templates/supplier-deliveries/history.html")).contains("lines[${s.index}].supplierInvoiceLine.id");
        assertThat(resource("templates/transfer-acts/form.html"))
                .contains("items[__${stat.index}__].id");
    }

    @Test
    void procurementDetailsSupportsRfqCancellationAndLineActions() throws IOException {
        assertThat(resource("templates/procurements/details.html"))
                .contains("/rfq-sent/cancel", "/lines/batch", "procurement-line-template", "data-add-all", ">Сохранить изменения</button>")
                .doesNotContain("/lines/{lineId}/quantity", "/lines/{lineId}/delete", "procurement-add-items", ">Сохранить</button>");
    }

    @Test
    void invoiceRegistryAndProcurementDetailsExposeSharedInvoiceWorkflow() throws IOException {
        assertThat(resource("templates/fragments/layout.html")).contains("th:href=\"@{/invoices}\"", ">Счета</a>");
        assertThat(resource("templates/procurements/details.html"))
                .contains("Добавить новый счет", "Присоединить позиции к существующему счету", "invoiceCandidates")
                .contains("Убрать из закупки");
        assertThat(resource("templates/supplier-invoices/list.html"))
                .contains("page-toolbar invoice-registry-toolbar", "Номер счета, поставщик или обозначение проекта",
                        "name=\"supplierId\"", "name=\"projectId\"", "btn btn-secondary btn-sm", "btn btn-ghost btn-sm")
                .contains("sort='date'", "sort='number'", "sort='supplier'");
        assertThat(resource("templates/supplier-invoices/global-details.html"))
                .contains("projectGroups", "Открыть файл", "Скачать", "Удалить счет полностью");
    }

    private String resource(String path) throws IOException {
        try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
            if (stream == null) {
                throw new IOException("Resource not found: " + path);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
