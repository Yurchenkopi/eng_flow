package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;

@Service
public class InvoiceLetterComposer {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final Pattern DESIGNATION = Pattern.compile("^([\\p{L}]+[0-9]+)(?:\\.[0-9]+)+$");
    private static final String COLUMNS = "Проект\tОбозначение\tНаименование\tКоличество";
    private static final String CELL = "border:1px solid #bac1c8;padding:5px 8px;text-align:left";

    private final SupplierInvoiceLineRepository lines;
    private final InvoiceMailFiles files;

    public InvoiceLetterComposer(SupplierInvoiceLineRepository lines, InvoiceMailFiles files) {
        this.lines = lines;
        this.files = files;
    }

    public record Bill(long id, String label, String filename, long size, boolean available, boolean repeat) {
    }

    public record Composition(String subject, String body, List<Bill> bills, List<Long> projectIds) {
    }

    private record Row(String project, long itemId, String designation, String name, String unit) {
    }

    private static String text(String value) {
        return value == null ? "" : value.replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]+", " ").strip();
    }

    static String label(SupplierInvoice invoice) {
        String supplier = text(invoice.getSupplier().getShortName());
        if (supplier.isEmpty()) {
            supplier = text(invoice.getSupplier().getName());
        }
        return supplier + " — счёт № " + text(invoice.getInvoiceNumber()) + " от " + DATE.format(invoice.getInvoiceDate());
    }

    private static Project project(SupplierInvoiceLine line) {
        return line.getProcurementLine().getProcurement().getProject();
    }

    private static Map<Long, String> projectCodes(List<SupplierInvoiceLine> rows) {
        Map<Long, String> full = new LinkedHashMap<>();
        Map<Long, String> codes = new LinkedHashMap<>();
        for (var line : rows) {
            var project = project(line);
            String designation = text(project.getDesignation());
            var match = DESIGNATION.matcher(designation);
            full.put(project.getId(), designation);
            codes.put(project.getId(), match.matches() ? match.group(1) : designation);
        }
        // Designations are unique, but two distinct projects can share the same short
        // prefix.
        // Fall back to the full designations for those projects rather than merge them.
        var counts = codes.values().stream().collect(Collectors.groupingBy(s -> s, Collectors.counting()));
        codes.replaceAll((id, code) -> counts.get(code) > 1 ? full.get(id) : code);
        return codes;
    }

    @Transactional(readOnly = true)
    public Composition compose(Collection<Long> ids) {
        var invoices = files.authorized(ids);
        var selected = invoices.stream().map(SupplierInvoice::getId).collect(Collectors.toSet());
        var rows = lines.findForInvoices(selected);
        var codes = projectCodes(rows);
        var allocations = rows.stream().collect(Collectors.groupingBy(row -> row.getSupplierInvoice().getId()));
        Map<String, List<String>> groups = new TreeMap<>();
        Map<String, String> attachmentNames = new LinkedHashMap<>();
        List<String> tables = new ArrayList<>();
        List<Bill> bills = new ArrayList<>();
        for (SupplierInvoice invoice : invoices) {
            String label = label(invoice);
            var positions = allocations.getOrDefault(invoice.getId(), List.of());
            if (positions.isEmpty()) {
                throw new IllegalArgumentException("Для счета не определен проект: " + label);
            }
            Set<Long> invoiceProjects = positions.stream().map(row -> project(row).getId()).collect(Collectors.toSet());
            if (invoiceProjects.size() == 1) {
                String code = codes.get(invoiceProjects.iterator().next());
                groups.computeIfAbsent(code, ignored -> new ArrayList<>()).add(label);
            } else {
                tables.add(distribution(label, positions, codes));
            }
            var original = files.inspect(invoice);
            boolean repeat = invoice.getPaymentSubmittedDate() != null || invoice.getPaidDate() != null;
            String filename = original == null
                    ? invoice.getFileOriginalName()
                    : attachmentNames.computeIfAbsent(invoice.getFileStorageName(), key -> original.document().filename());
            bills.add(new Bill(invoice.getId(), label, filename, original == null ? 0 : original.size(), original != null, repeat));
        }
        var sorted = codes.entrySet().stream().sorted(Map.Entry.comparingByValue()).toList();
        var subject = sorted.stream().map(Map.Entry::getValue).collect(Collectors.joining(" ")) + " СЧЕТА";
        var paragraphs = new ArrayList<String>();
        if (codes.size() > 1) {
            groups.forEach((code, labels) -> paragraphs.add(code + "\n"
                    + labels.stream().map(label -> "• " + label).collect(Collectors.joining("\n"))));
            paragraphs.addAll(tables);
        }
        return new Composition(subject, String.join("\n\n", paragraphs), List.copyOf(bills),
                sorted.stream().map(Map.Entry::getKey).toList());
    }

    private static String distribution(String label, List<SupplierInvoiceLine> positions, Map<Long, String> codes) {
        var order = Comparator.comparing(Row::project).thenComparing(Row::designation).thenComparing(Row::name)
                .thenComparingLong(Row::itemId).thenComparing(Row::unit);
        var amounts = new TreeMap<Row, BigDecimal>(order);
        for (var position : positions) {
            var item = position.getProcurementLine().getProjectItem().getCatalogItem();
            var row = new Row(codes.get(project(position).getId()), item.getId(), text(item.getDesignation()), text(item.getName()),
                    text(item.getUnit()));
            amounts.merge(row, position.getQuantity(), BigDecimal::add);
        }
        var block = new StringBuilder(label).append('\n').append(COLUMNS);
        amounts.forEach((row, quantity) -> block.append('\n').append(row.project()).append('\t').append(row.designation())
                .append('\t').append(row.name()).append('\t').append(RfqDocuments.quantityText(quantity))
                .append(row.unit().isBlank() ? "" : " " + row.unit()));
        return block.toString();
    }

    public List<MailTransport.Attachment> attachments(Collection<Long> ids) {
        return files.attachments(ids);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.replace("\r\n", "\n").replace('\r', '\n');
    }

    public String plain(String body, String signature) {
        String content = normalize(body);
        String sign = normalize(signature);
        return sign.isBlank() ? content : content.isBlank() ? sign : content + "\n\n" + sign;
    }

    private static String escaped(String value) {
        return HtmlUtils.htmlEscape(value, "UTF-8");
    }

    private static String paragraph(List<String> paragraph) {
        return "<p style=\"margin:0 0 12px\">" + paragraph.stream().map(InvoiceLetterComposer::escaped)
                .collect(Collectors.joining("<br>")) + "</p>";
    }

    /**
     * The editable source is text; consecutive four-column tab-delimited rows
     * become a real mail table.
     */
    public String html(String body, String signature) {
        String[] source = normalize(body).split("\n", -1);
        StringBuilder html = new StringBuilder();
        List<String> part = new ArrayList<>();
        int index = 0;
        while (index < source.length) {
            String line = source[index];
            if (!line.isEmpty() && line.split("\t", -1).length != 4) {
                part.add(line);
                index++;
                continue;
            }
            if (!part.isEmpty()) {
                html.append(paragraph(part));
                part.clear();
            }
            if (line.isEmpty()) {
                index++;
                continue;
            }
            html.append("<table style=\"border-collapse:collapse;margin:0 0 12px\"><thead>");
            boolean first = true;
            while (index < source.length) {
                String[] fields = source[index].split("\t", -1);
                if (fields.length != 4) {
                    break;
                }
                html.append("<tr>");
                String tag = first ? "th" : "td";
                for (String field : fields) {
                    html.append('<').append(tag).append(" style=\"").append(CELL).append("\">")
                            .append(escaped(field)).append("</").append(tag).append('>');
                }
                html.append("</tr>");
                if (first) {
                    html.append("</thead><tbody>");
                    first = false;
                }
                index++;
            }
            html.append("</tbody></table>");
        }
        if (!part.isEmpty()) {
            html.append(paragraph(part));
        }
        if (!normalize(signature).isBlank()) {
            html.append(paragraph(List.of(normalize(signature).split("\n", -1))));
        }
        return html.toString();
    }
}
