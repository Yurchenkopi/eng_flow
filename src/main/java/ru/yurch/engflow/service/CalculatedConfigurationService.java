package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.ContractLine;
import ru.yurch.engflow.model.ContractStatus;
import ru.yurch.engflow.model.ProcurementStatus;
import ru.yurch.engflow.model.CatalogItem;
import ru.yurch.engflow.repository.CatalogItemRepository;
import ru.yurch.engflow.security.AccessService;
import ru.yurch.engflow.service.ContractDemandService.Allocation;
import ru.yurch.engflow.service.ContractDemandService.Contribution;
import ru.yurch.engflow.service.ContractDemandService.Product;

@Service
@Transactional(readOnly = true)
public class CalculatedConfigurationService {

    public record Filter(String search, String manufacturer, Long supplierId, String article, String appliesFor,
            ProcurementStatus status, String deficit, List<String> paths, String sort, String direction, QuickFilter quick,
            List<String> costItems) {

        public Filter(
                String search,
                String manufacturer,
                Long supplierId,
                String article,
                String appliesFor,
                ProcurementStatus status,
                String deficit,
                List<String> paths,
                String sort,
                String direction) {
            this(search, manufacturer, supplierId, article, appliesFor, status, deficit, paths, sort, direction, null, null);
        }

        public QuickFilter activeQuick() {
            return quick == null ? QuickFilter.ALL : quick;
        }

        public Map<String, List<String>> parameters(boolean includeQuick) {
            Map<String, List<String>> values = new LinkedHashMap<>();
            put(values, "search", search);
            put(values, "supplierId", supplierId);
            put(values, "manufacturer", manufacturer);
            put(values, "article", article);
            put(values, "appliesFor", appliesFor);
            put(values, "status", status);
            put(values, "deficit", deficit);
            put(values, "sort", sort);
            put(values, "direction", direction);
            if (paths != null && !paths.isEmpty()) {
                values.put("paths", paths);
            }
            if (includeQuick) {
                put(values, "quick", quick);
            }
            return values;
        }

        private static void put(Map<String, List<String>> values, String name, Object value) {
            if (value != null && !value.toString().isBlank()) {
                values.put(name, List.of(value.toString()));
            }
        }

        public String summary() {
            List<String> values = new ArrayList<>();
            if (paths != null && !paths.isEmpty()) {
                values.add("разделы / подразделы: " + paths.size());
            }
            if (!blank(manufacturer)) {
                values.add("производитель: " + manufacturer);
            }
            if (!blank(article)) {
                values.add("артикул: " + article);
            }
            if (!blank(appliesFor)) {
                values.add("применяемость: " + appliesFor);
            }
            if (status != null) {
                values.add(status.getDisplayName());
            }
            if (!blank(deficit)) {
                values.add(switch (deficit) {
                    case "unplanned" -> "не запланировано";
                    case "unordered" -> "не заказано";
                    case "missing" -> "не получено";
                    case "excess" -> "излишек";
                    default -> "остаток";
                });
            }
            return String.join(" · ", values);
        }
    }

    public enum QuickFilter {

        ALL("Всего позиций"), UNREQUESTED("Не запрошено"), INVOICE("Ожидается счёт"), DELIVERY("Ожидается поставка"), WORKSHOP(
                "К передаче в цех");

        public final String label;

        QuickFilter(String label) {
            this.label = label;
        }

        boolean matches(ContractDemandService.Flow flow) {
            return switch (this) {
                case UNREQUESTED -> flow.unrequested().signum() > 0;
                case INVOICE -> flow.awaitingInvoice().signum() > 0;
                case DELIVERY -> flow.awaitingDelivery().signum() > 0;
                case WORKSHOP -> flow.forWorkshop().signum() > 0;
                case ALL -> true;
            };
        }
    }

    public record Leaf(String key, String label) {
    }

    public record Section(String label, List<Leaf> leaves) {
    }

    public record ProjectTree(String designation, List<Section> sections) {
    }

    public record Subsection(String label, BigDecimal quantity, BigDecimal transferred, List<Allocation> allocations) {

        public boolean hasSubsection() {
            return allocations.getFirst().subsectionId() != null;
        }

        public boolean hasDetails() {
            return allocations.size() > 1 || allocations.stream().anyMatch(a -> !blank(a.appliesFor()));
        }
    }

    public record WorkshopProgress(BigDecimal transferred, BigDecimal required) {

        private WorkshopProgress add(WorkshopProgress other) {
            return new WorkshopProgress(transferred.add(other.transferred), required.add(other.required));
        }
    }

    private static WorkshopProgress workshop(Stream<WorkshopProgress> values) {
        return values.reduce(new WorkshopProgress(BigDecimal.ZERO, BigDecimal.ZERO), WorkshopProgress::add);
    }

    public record AllocationSection(String label, BigDecimal quantity, WorkshopProgress workshop, List<Subsection> subsections) {

        public boolean hasChildren() {
            return subsections.size() > 1 || subsections.stream().anyMatch(s -> s.hasSubsection() || s.hasDetails());
        }
    }

    public record Part(Contribution source, BigDecimal visible, BigDecimal suggested, boolean permitted, List<AllocationSection> sections,
            String selection) {

        public WorkshopProgress workshop() {
            return CalculatedConfigurationService.workshop(sections.stream().map(AllocationSection::workshop));
        }

        public boolean selectable() {
            return permitted && suggested.signum() > 0;
        }
    }

    public record Row(Product product, String manufacturer, String suppliers, String sectionNames,
            BigDecimal visible, List<Part> parts) {

        public WorkshopProgress workshop() {
            return CalculatedConfigurationService.workshop(parts.stream().map(Part::workshop));
        }

        public boolean restricted() {
            return parts.stream().anyMatch(part -> !part.permitted());
        }
    }

    public record View(long units, List<Row> rows, List<ProjectTree> tree, Set<String> selectedPaths, boolean filtered,
            Map<QuickFilter, Integer> counts, QuickFilter quick) {
    }

    private final ContractDemandService demand;
    private final CatalogItemRepository catalog;
    private final AccessService access;

    public CalculatedConfigurationService(ContractDemandService demand, CatalogItemRepository catalog, AccessService access) {
        this.demand = demand;
        this.catalog = catalog;
        this.access = access;
    }

    public View view(List<ContractLine> members, ContractStatus status, Filter filter) {
        var summary = demand.calculate(members, status);
        var ids = summary.products().stream().map(Product::catalogId).toList();
        var products = ids.isEmpty()
                ? Map.<Long, CatalogItem>of()
                : catalog.findByIdIn(ids).stream().collect(Collectors.toMap(CatalogItem::getId, x -> x));
        Map<Long, Boolean> permitted = new LinkedHashMap<>();
        members.forEach(l -> permitted.computeIfAbsent(l.getProject().getId(), access::project));
        Set<String> paths = filter.paths() == null ? Set.of() : Set.copyOf(filter.paths());
        List<Row> rows = new ArrayList<>();
        Map<QuickFilter, Integer> counts = new EnumMap<>(QuickFilter.class);
        QuickFilter active = status == ContractStatus.ACTIVE ? filter.activeQuick() : QuickFilter.ALL;
        for (QuickFilter tile : QuickFilter.values()) {
            counts.put(tile, 0);
        }
        for (Product product : summary.products()) {
            CatalogItem item = products.get(product.catalogId());
            if (!matches(item.getManufacturer(), filter.manufacturer())
                    || (filter.supplierId() != null || !blank(filter.article())) && item.getItemSuppliers().stream()
                            .noneMatch(s -> (filter.supplierId() == null || filter.supplierId().equals(s.getSupplier().getId()))
                                    && matches(s.getSupplierArticle(), filter.article()))) {
                continue;
            }
            boolean productMatches = matches(product.designation(), filter.search()) || matches(product.name(), filter.search())
                    || matches(item.getManufacturer(), filter.search());
            List<Part> parts = new ArrayList<>();
            for (Contribution contribution : product.parts()) {
                List<Allocation> allocations = contribution.allocations().stream()
                        .filter(a -> paths.isEmpty() || paths.contains(path(contribution, a)))
                        .filter(a -> matches(a.appliesFor(), filter.appliesFor()))
                        .filter(a -> productMatches || matches(a.assembly(), filter.search()) || matches(a.subsection(), filter.search())
                                || matches(a.appliesFor(), filter.search()))
                        .toList();
                if (allocations.isEmpty() || !matchesDeficit(contribution.balance(), filter.deficit())) {
                    continue;
                }
                BigDecimal visible = quantity(allocations);
                BigDecimal suggested = visible.min(contribution.balance().unplanned());
                String selection = contribution.lineId() + ":" + contribution.itemId() + ":" +
                        allocations.stream().map(a -> a.id().toString()).collect(Collectors.joining("."));
                parts.add(new Part(contribution, visible, suggested,
                        status == ContractStatus.ACTIVE && permitted.getOrDefault(contribution.projectId(), false),
                        sections(allocations), selection));
            }
            if (parts.isEmpty()) {
                continue;
            }
            List<Contribution> displayed = parts.stream().map(Part::source).toList();
            var aggregate = new Product(product.catalogId(), product.designation(), product.name(), product.unit(),
                    displayed.stream().map(Contribution::required).reduce(BigDecimal.ZERO, BigDecimal::add), displayed);
            if (filter.status() != null && aggregate.progress().status() != filter.status()) {
                continue;
            }
            var flow = aggregate.flow();
            for (QuickFilter tile : QuickFilter.values()) {
                if (tile.matches(flow)) {
                    counts.merge(tile, 1, Integer::sum);
                }
            }
            if (!active.matches(flow)) {
                continue;
            }
            String sections = parts.stream().flatMap(p -> p.sections().stream()).map(AllocationSection::label).distinct()
                    .collect(Collectors.joining(", "));
            rows.add(new Row(aggregate, item.getManufacturer(), item.getSupplierSummary(), sections,
                    parts.stream().map(Part::visible).reduce(BigDecimal.ZERO, BigDecimal::add), List.copyOf(parts)));
        }
        Comparator<Row> comparator = switch (Objects.toString(filter.sort(), "designation")) {
            case "name" -> Comparator.comparing(row -> row.product().name(), String.CASE_INSENSITIVE_ORDER);
            case "quantity" -> Comparator.comparing(Row::visible);
            case "manufacturer" -> Comparator.comparing(row -> Objects.toString(row.manufacturer(), ""), String.CASE_INSENSITIVE_ORDER);
            case "section" -> Comparator.comparing(Row::sectionNames, String.CASE_INSENSITIVE_ORDER);
            default -> Comparator.comparing(row -> Objects.toString(row.product().designation(), ""), String.CASE_INSENSITIVE_ORDER);
        };
        rows.sort(("desc".equals(filter.direction()) ? comparator.reversed() : comparator).thenComparing(row -> row.product().catalogId()));
        return new View(summary.units(), List.copyOf(rows), tree(summary.products()), paths,
                !paths.isEmpty() || !blank(filter.appliesFor()) || !blank(filter.search()), counts, active);
    }

    public record EngineeringView(List<ru.yurch.engflow.model.ProjectItem> items,
            Map<Long, BigDecimal> quantities, Map<Long, String> sectionNames, List<ProjectTree> tree, Set<String> selectedPaths,
            Map<Long, List<AllocationSection>> hierarchy, Map<Long, String> notes) {

        public String rfqKey(Long item) {
            var ids = hierarchy.getOrDefault(item, List.of()).stream()
                    .flatMap(section -> section.subsections().stream())
                    .flatMap(subsection -> subsection.allocations().stream())
                    .map(allocation -> allocation.id().toString()).collect(Collectors.joining("."));
            return "0:" + item + (ids.isEmpty() ? "" : ":" + ids);
        }
    }

    public EngineeringView engineering(
            List<ru.yurch.engflow.model.ProjectItem> all,
            List<ru.yurch.engflow.model.ProjectItem> candidates,
            Filter filter,
            String designation,
            Map<Long, BigDecimal> transferred) {
        Set<String> paths = filter.paths() == null ? Set.of() : Set.copyOf(filter.paths());
        Map<Long, BigDecimal> quantities = new LinkedHashMap<>();
        Map<Long, String> sectionNames = new LinkedHashMap<>();
        Map<Long, List<AllocationSection>> hierarchy = new LinkedHashMap<>();
        Map<Long, String> notes = new LinkedHashMap<>();
        List<ru.yurch.engflow.model.ProjectItem> result = new ArrayList<>();
        for (var item : candidates) {
            var product = item.getCatalogItem();
            if (!matches(product.getManufacturer(), filter.manufacturer())
                    || !blank(filter.article()) && product.getItemSuppliers().stream()
                            .noneMatch(link -> matches(link.getSupplierArticle(), filter.article())
                                    && (filter.supplierId() == null || filter.supplierId().equals(link.getSupplier().getId())))) {
                continue;
            }
            var selected = item.getAllocations().stream().filter(a -> paths.isEmpty() || paths.contains(engineeringPath(item, a)))
                    .filter(a -> matches(a.getAppliesFor(), filter.appliesFor())).toList();
            if (selected.isEmpty()) {
                continue;
            }
            hierarchy.put(item.getId(), sections(selected.stream().map(a -> {
                var section = a.getProjectAssembly();
                var sub = a.getProjectSubsection();
                if (a.getNotes() != null) {
                    notes.put(a.getId(), a.getNotes());
                }
                return new Allocation(a.getId(), section == null ? null : section.getId(), section == null ? null : section.getName(),
                        sub == null ? null : sub.getId(), sub == null ? null : sub.getDesignation(), a.getAppliesFor(),
                        a.getQuantity(), a.getQuantity(), transferred.getOrDefault(a.getId(), BigDecimal.ZERO));
            }).toList()));
            result.add(item);
            quantities.put(item.getId(), selected.stream().map(a -> a.getQuantity()).reduce(BigDecimal.ZERO, BigDecimal::add));
            sectionNames.put(item.getId(),
                    selected.stream().map(a -> a.getProjectAssembly() == null ? "Без раздела" : a.getProjectAssembly().getName())
                            .distinct().collect(Collectors.joining(", ")));
        }
        Map<String, Map<String, Leaf>> sections = new TreeMap<>();
        for (var item : all) {
            for (var allocation : item.getAllocations()) {
                var section = allocation.getProjectAssembly();
                var sub = allocation.getProjectSubsection();
                String key = (section == null ? "Без раздела" : section.getName()) + " [" + (section == null ? 0 : section.getId()) + "]";
                String path = engineeringPath(item, allocation);
                sections.computeIfAbsent(key, k -> new TreeMap<>()).putIfAbsent(path,
                        new Leaf(path, sub == null ? "Без подраздела" : sub.getDesignation()));
            }
        }
        List<ProjectTree> tree = all.isEmpty()
                ? List.of()
                : List.of(new ProjectTree(designation,
                        sections.entrySet().stream().map(s -> new Section(s.getKey().substring(0, s.getKey().lastIndexOf(" [")),
                                List.copyOf(s.getValue().values()))).toList()));
        return new EngineeringView(result, quantities, sectionNames, tree, paths, hierarchy, notes);
    }

    private static String engineeringPath(
            ru.yurch.engflow.model.ProjectItem item,
            ru.yurch.engflow.model.ProjectItemAllocation allocation) {
        return item.getProject().getId() + ":" + (allocation.getProjectAssembly() == null ? 0 : allocation.getProjectAssembly().getId())
                + ":" + (allocation.getProjectSubsection() == null ? 0 : allocation.getProjectSubsection().getId());
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean matches(String value, String search) {
        return blank(search) || value != null && value.toLowerCase(Locale.ROOT).contains(search.strip().toLowerCase(Locale.ROOT));
    }

    private static boolean matchesDeficit(ContractDemandService.Balance balance, String filter) {
        if (filter == null) {
            return true;
        }
        return switch (filter) {
            case "unplanned" -> balance.unplanned().signum() > 0;
            case "unordered" -> balance.unordered().signum() > 0;
            case "missing" -> balance.missing().signum() > 0;
            case "excess" -> balance.excess().signum() > 0;
            default -> true;
        };
    }

    private static String path(Contribution c, Allocation a) {
        return c.projectId() + ":" + Objects.toString(a.assemblyId(), "0") + ":" + Objects.toString(a.subsectionId(), "0");
    }

    private static BigDecimal quantity(List<Allocation> rows) {
        return rows.stream().map(Allocation::required).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal transferred(List<Allocation> rows) {
        return rows.stream().map(Allocation::transferred).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static List<AllocationSection> sections(List<Allocation> rows) {
        return rows.stream().collect(Collectors.groupingBy(a -> Objects.toString(a.assemblyId(), "0"),
                LinkedHashMap::new, Collectors.toList())).values().stream().map(group -> {
                    var subs = group.stream().collect(Collectors.groupingBy(a -> Objects.toString(a.subsectionId(), "0"),
                            LinkedHashMap::new, Collectors.toList())).values().stream()
                            .map(sub -> new Subsection(Objects.toString(sub.getFirst().subsection(), "Без подраздела"),
                                    quantity(sub), transferred(sub), sub))
                            .toList();
                    var workshop = workshop(subs.stream().filter(Subsection::hasSubsection)
                            .map(sub -> new WorkshopProgress(sub.transferred(), sub.quantity())));
                    return new AllocationSection(Objects.toString(group.getFirst().assembly(), "Без раздела"),
                            quantity(group), workshop, subs);
                }).toList();
    }

    private static List<ProjectTree> tree(List<Product> products) {
        Map<Long, String> labels = new LinkedHashMap<>();
        Map<Long, Map<String, Map<String, Leaf>>> projects = new LinkedHashMap<>();
        for (Product p : products) {
            for (Contribution c : p.parts()) {
                labels.put(c.projectId(), c.designation());
                for (Allocation a : c.allocations()) {
                    projects.computeIfAbsent(c.projectId(), id -> new TreeMap<>())
                            .computeIfAbsent(Objects.toString(a.assembly(), "Без раздела") + " [" +
                                    Objects.toString(a.assemblyId(), "0") + "]", id -> new TreeMap<>())
                            .putIfAbsent(path(c, a), new Leaf(path(c, a), Objects.toString(a.subsection(), "Без подраздела")));
                }
            }
        }
        return projects.entrySet().stream().map(p -> new ProjectTree(labels.get(p.getKey()),
                p.getValue().entrySet().stream().map(s -> new Section(s.getKey().substring(0, s.getKey().lastIndexOf(" [")),
                        List.copyOf(s.getValue().values()))).toList()))
                .toList();
    }
}
