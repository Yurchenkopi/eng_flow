package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.model.ProjectItem;
import ru.yurch.engflow.model.ProjectItemAllocation;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;

import static org.assertj.core.api.Assertions.assertThat;

class TransferActPdfRendererTest {

    @Test
    void rendersTemplateColumnsAndDatesUnderSignatures() throws Exception {
        TransferAct act = act(2);
        byte[] bytes = new TransferActExportService().pdf(act);
        Path directory = Path.of("target/act-export-qa");
        Files.createDirectories(directory);
        Files.write(directory.resolve("sample.pdf"), bytes);
        try (var document = Loader.loadPDF(bytes)) {
            assertThat(document.getNumberOfPages()).isEqualTo(1);
            assertThat(document.getPage(0).getMediaBox().getWidth()).isEqualTo(612.1f);
            String text = new PDFTextStripper().getText(document).replaceAll("\\s+", " ");
            assertThat(text).contains("Акт приема-передачи изделий", "Применяется", "Номер цеховой",
                    "ИТ342.01.01.103", "ИТ342.01.02.003", "26.08.2026", "27.08.2026");
            assertThat(text.indexOf("26.08.2026")).isGreaterThan(text.indexOf("Сдал"));
            assertThat(text.indexOf("27.08.2026")).isGreaterThan(text.indexOf("Принял"));
            assertThat(text).doesNotContain("Проект:");
            ImageIO.write(new PDFRenderer(document).renderImageWithDPI(0, 120), "png", directory.resolve("sample.png").toFile());
            if (Files.exists(directory.resolve("reference.pdf"))) {
                try (var reference = Loader.loadPDF(directory.resolve("reference.pdf").toFile())) {
                    ImageIO.write(new PDFRenderer(reference).renderImageWithDPI(0, 120), "png",
                            directory.resolve("reference.png").toFile());
                }
            }
        }
    }

    @Test
    void longActKeepsEveryRowAndSignaturesOnLastPage() throws Exception {
        TransferAct act = act(130);
        act.getItems().get(0).setAppliesFor("Очень длинное назначение ".repeat(30));
        byte[] bytes = new TransferActExportService().pdf(act);
        try (var document = Loader.loadPDF(bytes)) {
            assertThat(document.getNumberOfPages()).isGreaterThan(2);
            String text = new PDFTextStripper().getText(document);
            for (int index = 0; index < 130; index++) {
                assertThat(text).contains("ROW" + index + "END");
            }
            PDFTextStripper lastPage = new PDFTextStripper();
            lastPage.setStartPage(document.getNumberOfPages());
            assertThat(lastPage.getText(document)).contains("Сдал", "Принял", "26.08.2026", "27.08.2026");
        }
    }

    private TransferAct act(int count) {
        TransferAct act = new TransferAct();
        act.setNumber(1);
        act.setYear(2026);
        act.setDeliveredDate(LocalDate.of(2026, 8, 26));
        act.setReceivedDate(LocalDate.of(2026, 8, 27));
        act.setDeliveredBy("Иванов И.И.");
        act.setReceivedBy("Петров П.П.");
        for (int index = 0; index < count; index++) {
            CatalogItem catalog = new CatalogItem();
            catalog.setId((long) index);
            catalog.setDesignation(count == 2 ? (index == 0 ? "ИТ342.01.01.103" : "ИТ342.01.02.003") : "ROW" + index + "END");
            ProjectItem item = new ProjectItem();
            item.setCatalogItem(catalog);
            ProjectItemAllocation allocation = new ProjectItemAllocation();
            allocation.setProjectItem(item);
            TransferActItem line = new TransferActItem();
            line.setProjectItemAllocation(allocation);
            line.setAppliesFor(catalog.getDesignation());
            line.setQuantity(BigDecimal.ONE);
            act.getItems().add(line);
        }
        return act;
    }
}
