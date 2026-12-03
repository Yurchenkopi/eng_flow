package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import ru.yurch.engflow.model.TransferAct;
import ru.yurch.engflow.model.TransferActItem;

@Service
public class TransferActExportService {

    public byte[] docx(TransferAct act) {
        prepare(act);
        return TransferActDocxRenderer.render(act);
    }

    public byte[] pdf(TransferAct act) {
        prepare(act);
        return TransferActPdfRenderer.render(act);
    }

    private void prepare(TransferAct act) {
        act.getItems().sort(Comparator.comparing(this::designationKey, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(line -> text(line.getAppliesFor()), String.CASE_INSENSITIVE_ORDER));
        Map<String, BigDecimal> totals = act.getItems().stream()
                .collect(Collectors.groupingBy(this::designationKey, LinkedHashMap::new,
                        Collectors.reducing(BigDecimal.ZERO, TransferActItem::getQuantity, BigDecimal::add)));
        act.getItems().forEach(line -> line.setTotalSameCatalogItem(totals.get(designationKey(line))));
    }

    private String designationKey(TransferActItem line) {
        return text(line.getSourceDesignation()).trim().toLowerCase(java.util.Locale.ROOT);
    }

    private String text(String value) {
        return value == null ? "" : value;
    }

}
