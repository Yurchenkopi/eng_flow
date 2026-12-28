package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.model.Contract;
import ru.yurch.engflow.model.Project;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.model.SupplierInvoiceLine;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;

@Service
public class InvoiceLetterComposer {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final Pattern DESIGNATION = Pattern.compile("^([\\p{L}]+[0-9]+)(?:\\.[0-9]+)+$");
    private static final String COLUMNS = "Проект\tДоговор\tОбозначение\tНаименование\tКоличество";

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

    private record Scope(long projectId, Long contractId) {
    }

    private record Row(Scope scope, long itemId, String designation, String name, String unit) {
    }

    private record Allocation(Bill bill, List<Scope> scopes, List<SupplierInvoiceLine> positions) {

        boolean distributed() {
            return scopes.size() > 1;
        }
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

    private static Contract contract(SupplierInvoiceLine line) {
        var link = line.getProcurementLine().getProcurement().getContractLine();
        return link == null ? null : link.getContract();
    }

    private static Scope scope(SupplierInvoiceLine line) {
        var contract = contract(line);
        return new Scope(project(line).getId(), contract == null ? null : contract.getId());
    }

    private static Map<Scope, String> contractLabels(List<SupplierInvoiceLine> rows) {
        Map<Scope, Contract> contracts = new LinkedHashMap<>();
        rows.forEach(row -> contracts.putIfAbsent(scope(row), contract(row)));
        Map<Scope, String> result = new LinkedHashMap<>();
        contracts.forEach((scope, header) -> result.put(scope,
                header == null ? "Договор не указан" : "№ " + text(header.getNumber()).replaceFirst("^№\\s*", "")));
        // A contract number is unique per customer, not per project. Only disambiguate
        // colliding numbers, without leaking identifiers for the usual case.
        distinguish(result, (scope, label) -> label + " (" + text(contracts.get(scope).getCustomer().getName()) + ")");
        // Two different customers may even have identical display names.
        distinguish(result, (scope, label) -> label + " [ID " + scope.contractId() + "]");
        return result;
    }

    private static void distinguish(Map<Scope, String> labels, BiFunction<Scope, String, String> qualify) {
        var counts = labels.entrySet().stream().collect(Collectors.groupingBy(e -> e.getKey().projectId(),
                Collectors.groupingBy(Map.Entry::getValue, Collectors.counting())));
        labels.replaceAll((scope, label) -> counts.get(scope.projectId()).get(label) > 1 ? qualify.apply(scope, label) : label);
    }

    @Transactional(readOnly = true)
    public Composition compose(Collection<Long> ids) {
        var invoices = files.authorized(ids);
        var selected = invoices.stream().map(SupplierInvoice::getId).collect(Collectors.toSet());
        var rows = lines.findForInvoices(selected);
        var codes = projectCodes(rows);
        var contracts = contractLabels(rows);
        var scopeOrder = scopeOrder(codes, contracts);
        var allocations = rows.stream().collect(Collectors.groupingBy(row -> row.getSupplierInvoice().getId()));
        List<Allocation> listed = new ArrayList<>();
        Map<String, String> attachmentNames = new LinkedHashMap<>();
        for (SupplierInvoice invoice : invoices) {
            String label = label(invoice);
            var positions = allocations.getOrDefault(invoice.getId(), List.of());
            if (positions.isEmpty()) {
                throw new IllegalArgumentException("Для счета не определен проект: " + label);
            }
            var scopes = positions.stream().map(InvoiceLetterComposer::scope).distinct().sorted(scopeOrder).toList();
            var original = files.inspect(invoice);
            boolean repeat = invoice.getPaymentSubmittedDate() != null || invoice.getPaidDate() != null;
            String filename = original == null
                    ? invoice.getFileOriginalName()
                    : attachmentNames.computeIfAbsent(invoice.getFileStorageName(), key -> original.document().filename());
            var bill = new Bill(invoice.getId(), label, filename, original == null ? 0 : original.size(), original != null, repeat);
            listed.add(new Allocation(bill, scopes, positions));
        }
        var sorted = codes.entrySet().stream().sorted(Map.Entry.comparingByValue()).toList();
        var subject = sorted.stream().map(Map.Entry::getValue).collect(Collectors.joining(" ")) + " СЧЕТА";
        String body = composeBody(listed, codes, contracts, scopeOrder);
        return new Composition(subject, body, listed.stream().map(Allocation::bill).toList(),
                sorted.stream().map(Map.Entry::getKey).toList());
    }

    private static Comparator<Scope> scopeOrder(Map<Long, String> codes, Map<Scope, String> contracts) {
        return Comparator.comparing((Scope key) -> codes.get(key.projectId())).thenComparingLong(Scope::projectId)
                .thenComparing(contracts::get).thenComparing(Scope::contractId, Comparator.nullsLast(Comparator.naturalOrder()));
    }

    private static String filename(Allocation invoice) {
        String name = invoice.bill().filename();
        return name == null || name.isBlank() ? "Файл не указан" : name;
    }

    private static String composeBody(
            List<Allocation> listed,
            Map<Long, String> codes,
            Map<Scope, String> contracts,
            Comparator<Scope> scopeOrder) {
        if (contracts.size() == 1 && contracts.keySet().iterator().next().contractId() != null) {
            return "";
        }
        var byFile = Comparator.comparing(InvoiceLetterComposer::filename).thenComparingLong(invoice -> invoice.bill().id());
        var ordinary = listed.stream().filter(invoice -> !invoice.distributed())
                .sorted(Comparator.comparing((Allocation invoice) -> invoice.scopes().getFirst(), scopeOrder).thenComparing(byFile))
                .toList();
        var distributed = listed.stream().filter(Allocation::distributed).sorted(byFile).toList();
        var blocks = new ArrayList<String>();
        if (listed.size() > 1 || distributed.isEmpty()) {
            var summary = new StringBuilder("Проект\tДоговор\tСчёт");
            for (var invoice : ordinary) {
                var key = invoice.scopes().getFirst();
                summary.append('\n').append(codes.get(key.projectId())).append('\t').append(contracts.get(key))
                        .append('\t').append(filename(invoice));
            }
            for (var invoice : distributed) {
                // A continuation carries another aligned project/contract pair, never a
                // repeated filename.
                var pairs = invoice.scopes().stream().collect(Collectors.groupingBy(Scope::projectId, LinkedHashMap::new,
                        Collectors.mapping(contracts::get, Collectors.joining(", "))));
                boolean first = true;
                for (var entry : pairs.entrySet()) {
                    summary.append('\n').append(codes.get(entry.getKey())).append('\t').append(entry.getValue()).append('\t');
                    if (first) {
                        summary.append(filename(invoice));
                        first = false;
                    }
                }
                summary.append("\n\tРаспределение позиций — ниже");
            }
            blocks.add(summary.toString());
        }
        for (var invoice : distributed) {
            blocks.add(distribution(filename(invoice), invoice.positions(), codes, contracts));
        }
        return String.join("\n\n", blocks);
    }

    private static String distribution(
            String label,
            List<SupplierInvoiceLine> positions,
            Map<Long, String> codes,
            Map<Scope, String> contracts) {
        var order = Comparator.comparing(Row::scope, scopeOrder(codes, contracts))
                .thenComparing(Row::designation).thenComparing(Row::name).thenComparingLong(Row::itemId).thenComparing(Row::unit);
        var amounts = new TreeMap<Row, BigDecimal>(order);
        for (var position : positions) {
            var item = position.getProcurementLine().getProjectItem().getCatalogItem();
            var row = new Row(scope(position), item.getId(), text(item.getDesignation()), text(item.getName()),
                    text(item.getUnit()));
            amounts.merge(row, position.getQuantity(), BigDecimal::add);
        }
        var block = new StringBuilder(label).append('\n').append(COLUMNS);
        amounts.forEach((row, quantity) -> block.append('\n').append(codes.get(row.scope().projectId())).append('\t')
                .append(contracts.get(row.scope()))
                .append('\t').append(row.designation())
                .append('\t').append(row.name()).append('\t').append(RfqDocuments.quantityText(quantity))
                .append(row.unit().isBlank() ? "" : " " + row.unit()));
        return block.toString();
    }

    public List<MailTransport.Attachment> attachments(Collection<Long> ids) {
        return files.attachments(ids);
    }

    public String plain(String body, String signature) {
        return InvoiceMailBody.plain(body, signature);
    }

    public String html(String body, String signature) {
        return InvoiceMailBody.html(body, signature);
    }
}
