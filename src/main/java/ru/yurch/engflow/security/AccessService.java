package ru.yurch.engflow.security;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.yurch.engflow.model.UserRole;

@Service("access")
public class AccessService {

    private static final Object CREATED_ITEMS = new Object();
    private final CurrentUserService current;
    private final JdbcTemplate jdbc;

    public AccessService(CurrentUserService current, JdbcTemplate jdbc) {
        this.current = current;
        this.jdbc = jdbc;
    }

    public boolean admin() {
        var actor = current.find();
        return actor != null && actor.has(UserRole.ADMIN);
    }

    public boolean lead() {
        var actor = current.find();
        return actor != null && actor.has(UserRole.LEAD_ENGINEER);
    }

    public boolean accountant() {
        var actor = current.find();
        return actor != null && actor.has(UserRole.ACCOUNTANT);
    }

    public boolean pay() {
        return admin() || accountant();
    }

    public boolean switchDesks() {
        return admin() || (lead() && accountant());
    }

    public boolean createProject() {
        return admin() || lead();
    }

    public boolean createReference() {
        return createProject();
    }

    public boolean receive() {
        return current.find() != null;
    }

    public boolean editReceipt(Long author) {
        return admin() || author != null && author.equals(userId());
    }

    private boolean ownsReceipt(Long id) {
        return admin() || jdbc.queryForObject(
                "select count(*) from supplier_deliveries where id=? and created_by_id=?", Long.class, id, userId()) > 0;
    }

    public Long userId() {
        var actor = current.find();
        return actor == null ? null : actor.id();
    }

    public boolean project(Long id) {
        if (admin()) {
            return true;
        }
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet
                && Set.of("GET", "HEAD").contains(servlet.getRequest().getMethod())) {
            return assignedProject(id);
        }
        return id != null && lead() && jdbc.queryForObject("select count(*) from project_responsible_engineers"
                + " where project_id=? and app_user_id=?", Long.class, id, userId()) > 0;
    }

    public boolean hasProjectActions(Collection<ru.yurch.engflow.model.Project> projects) {
        return projects.stream().anyMatch(project -> assignedProject(project.getId()));
    }

    private boolean assignedProject(Long id) {
        if (admin()) {
            return true;
        }
        if (!lead() || id == null) {
            return false;
        }
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            var request = servlet.getRequest();
            String key = AccessService.class.getName() + ".projects." + userId();
            if (request.getAttribute(key) instanceof Set<?> ids) {
                return ids.contains(id);
            }
            var ids = Set.copyOf(jdbc.queryForList(
                    "select project_id from project_responsible_engineers where app_user_id=?", Long.class, userId()));
            request.setAttribute(key, ids);
            return ids.contains(id);
        }
        return jdbc.queryForObject("select count(*) from project_responsible_engineers"
                + " where project_id=? and app_user_id=?", Long.class, id, userId()) > 0;
    }

    public boolean canOpenForm(String path) {
        if (path.endsWith("/edit")) {
            String target = path.substring(0, path.length() - 5);
            var invoice = java.util.regex.Pattern.compile("(?:^|.*/)invoices/(\\d+)$").matcher(target);
            return canPost(target) && (!invoice.matches() || jdbc.queryForObject(
                    "select count(*) from supplier_invoices where id=? and paid_date is not null",
                    Long.class, Long.valueOf(invoice.group(1))) == 0);
        }
        return canCreateAt(path);
    }

    public boolean contract(Long id) {
        return admin() || lead() && jdbc.queryForObject("""
                select count(*) from contracts c where c.id=? and not exists (
                    select 1 from contract_lines l where l.contract_id=c.id and not exists (
                        select 1 from project_responsible_engineers r where r.project_id=l.project_id and r.app_user_id=?))
                """, Long.class, id, userId()) > 0;
    }

    public boolean invoice(Long id) {
        if (admin()) {
            return true;
        }
        if (!lead() || id == null) {
            return false;
        }
        var projects = jdbc.queryForList("""
                select distinct p.project_id from supplier_invoice_lines l
                join procurement_lines pl on pl.id=l.procurement_line_id join procurements p on p.id=pl.procurement_id
                where l.supplier_invoice_id=?
                """, Long.class, id);
        if (projects.isEmpty()) {
            return jdbc.queryForObject("select count(*) from supplier_invoices where id=? and created_by_id=?", Long.class, id,
                    userId()) > 0;
        }
        return projects.stream().allMatch(this::project);
    }

    public boolean invoiceLine(Long id) {
        return admin() || project(projectOf("invoice-line", id));
    }

    private static String applicationPath(String url) {
        String path = java.net.URI.create(url).getPath();
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            String context = servlet.getRequest().getContextPath();
            if (path.startsWith(context + "/")) {
                return path.substring(context.length());
            }
        }
        return path;
    }

    public boolean canPost(String url) {
        if (url == null || current.find() == null) {
            return false;
        }
        String path = applicationPath(url);
        if (admin()) {
            return true;
        }
        // Personal correspondence is independent of project roles. The service
        // verifies the persisted owner of every batch, including for administrators.
        if (path.equals("/letters/preview") || path.equals("/letters/import-recipients")
                || path.matches("/letters/[a-fA-F0-9-]{36}/(start|next|stop|copies/[0-9]+)")) {
            return true;
        }
        if (path.matches("/invoices/[0-9]+/confirm-payment")) {
            return pay();
        }
        if (path.startsWith("/invoices/payment-mail/")) {
            return lead() && (path.equals("/invoices/payment-mail/preview") || path.equals("/invoices/payment-mail/revise")
                    || path.matches("/invoices/payment-mail/[a-fA-F0-9-]{36}/(send|retry-copy)"));
        }
        if (path.startsWith("/supplier-requests/")) {
            return lead();
        }
        if (path.equals("/account/password") || path.equals("/account/interface") || path.equals("/account/rfq-signature")
                || path.equals("/account/mail") || path.equals("/account/mail/check") || path.equals("/account/mail/test")
                || path.equals("/account/mail/disconnect")) {
            return true;
        }
        // Both configuration summaries use POST only to carry long selections; neither
        // endpoint mutates data.
        if (path.matches("/(?:projects|contracts)/[0-9]+/configuration/cost-summary")) {
            return true;
        }
        if (path.equals("/logout")) {
            return true;
        }
        if (path.equals("/projects")) {
            return createProject();
        }
        if (path.equals("/catalog-items") || path.equals("/organizations")) {
            return createReference();
        }
        if (path.startsWith("/catalog-items/") || path.startsWith("/organizations/") || path.startsWith("/directories/")
                || path.startsWith("/admin/")) {
            return false;
        }
        if (path.matches("/invoices/[0-9]+/deliveries")) {
            return receive();
        }
        var receipt = java.util.regex.Pattern.compile(
                "/projects/[0-9]+/procurements/[0-9]+/deliveries/([0-9]+)(?:/delete)?").matcher(path);
        if (receipt.matches()) {
            return ownsReceipt(Long.valueOf(receipt.group(1)));
        }
        var invoices = java.util.regex.Pattern.compile("^/invoices/(\\d+)(?:/.*)?$").matcher(path);
        if (invoices.matches()) {
            return invoice(Long.valueOf(invoices.group(1)));
        }
        var projectPath = java.util.regex.Pattern.compile("^/projects/(\\d+)(.*)$").matcher(path);
        if (projectPath.matches()) {
            long projectId = Long.parseLong(projectPath.group(1));
            String rest = projectPath.group(2);
            if (rest.startsWith("/contracts/")) {
                var header = java.util.regex.Pattern.compile("/contracts/([0-9]+)/header").matcher(rest);
                if (header.matches()) {
                    return project(projectId) && contract(Long.valueOf(header.group(1)));
                }
                return !rest.endsWith("/delete") && project(projectId);
            }
            if (rest.equals("/configuration/cost")) {
                return true;
            }
            var commonInvoice = java.util.regex.Pattern.compile("/procurements/\\d+/invoices/(\\d+)(.*)").matcher(rest);
            if (commonInvoice.matches()) {
                String suffix = commonInvoice.group(2);
                if (suffix.startsWith("/lines") || suffix.equals("/delete")) {
                    return project(projectId);
                }
                return invoice(Long.valueOf(commonInvoice.group(1)));
            }
            return project(projectId);
        }
        var entity = java.util.regex.Pattern.compile("^/(transfer-acts|material-transfers)/(\\d+)(?:/.*)?$").matcher(path);
        if (entity.matches()) {
            return project(projectOf(entity.group(1).equals("transfer-acts") ? "act" : "material", Long.valueOf(entity.group(2))));
        }
        if (path.matches("/material-transfers/projects/\\d+/delete-selected")) {
            return project(Long.valueOf(path.split("/")[3]));
        }
        if (path.equals("/transfer-acts") || path.equals("/material-transfers") || path.startsWith("/transfer-acts/add-")) {
            var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
                String id = servlet.getRequest().getParameter("projectId");
                if (id == null) {
                    id = servlet.getRequest().getParameter("project.id");
                }
                if (id == null) {
                    var contextProject = java.util.regex.Pattern.compile("^/projects/(\\d+)(?:/.*)?$")
                            .matcher(servlet.getRequest().getRequestURI().substring(servlet.getRequest().getContextPath().length()));
                    if (contextProject.matches()) {
                        id = contextProject.group(1);
                    }
                }
                return id != null && id.matches("\\d+") && project(Long.valueOf(id));
            }
        }
        return false;
    }

    public boolean canCreateAt(String url) {
        if (url == null) {
            return false;
        }
        String path = applicationPath(url);
        if (path.equals("/projects/new")) {
            return createProject();
        }
        if (path.equals("/catalog-items/new") || path.matches("/catalog-items/\\d+/copy") || path.equals("/organizations/new")) {
            return createReference();
        }
        if (path.endsWith("/new")) {
            return canPost(path.substring(0, path.length() - 4));
        }
        return canPost(url);
    }

    public Long projectOf(String kind, Long id) {
        if (id == null) {
            return null;
        }
        String query = switch (kind) {
            case "project" -> "select id from projects where id=?";
            case "item" -> "select project_id from project_items where id=?";
            case "assembly" -> "select project_id from project_assemblies where id=?";
            case "procurement" -> "select project_id from procurements where id=?";
            case "delivery" -> "select p.project_id from supplier_deliveries d join procurements p on p.id=d.procurement_id where d.id=?";
            case "act" -> "select project_id from transfer_acts where id=?";
            case "material" -> "select project_id from material_transfers where id=?";
            case "laser" -> "select project_id from laser_cutting_orders where id=?";
            case "allocation" ->
                "select i.project_id from project_item_allocations a join project_items i on i.id=a.project_item_id where a.id=?";
            case "laser-item" ->
                "select o.project_id from laser_cutting_items i join laser_cutting_orders o on o.id=i.laser_cutting_order_id where i.id=?";
            case "invoice-line" -> """
                    select p.project_id from supplier_invoice_lines l join procurement_lines pl on pl.id=l.procurement_line_id
                    join procurements p on p.id=pl.procurement_id where l.id=?
                    """;
            default -> throw new IllegalArgumentException("Неизвестная сущность");
        };
        var result = jdbc.queryForList(query, Long.class, id);
        return result.isEmpty() ? null : result.getFirst();
    }

    public void createdItem(long id) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Нет транзакции создания");
        }
        if (!TransactionSynchronizationManager.hasResource(CREATED_ITEMS)) {
            TransactionSynchronizationManager.bindResource(CREATED_ITEMS, new HashSet<Long>());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(CREATED_ITEMS);
                }
            });
        }
        createdItems().add(id);
    }

    public void finishedItem(long id) {
        if (TransactionSynchronizationManager.hasResource(CREATED_ITEMS)) {
            createdItems().remove(id);
        }
    }

    public void requireProjectSelection(String kind, Long expected, Collection<Long> ids) {
        for (Long id : ids) {
            Long actual = projectOf(kind, id);
            if (actual == null || !actual.equals(expected) || !project(actual)) {
                throw new org.springframework.security.access.AccessDeniedException("Выбраны записи другого проекта");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Set<Long> createdItems() {
        Object value = TransactionSynchronizationManager.getResource(CREATED_ITEMS);
        return value == null ? Set.of() : (Set<Long>) value;
    }

    public boolean authorize(MethodInvocation invocation) {
        if (current.find() == null) {
            return false;
        }
        if (admin()) {
            return true;
        }
        String type = invocation.getMethod().getDeclaringClass().getSimpleName();
        String method = invocation.getMethod().getName();
        Object[] args = invocation.getArguments();
        return switch (type) {
            case "CatalogItemFormService" -> method.equals("save") && args[0] == null && lead();
            case "CatalogItemService" -> method.equals("create") && lead();
            case "OrganizationService" -> method.equals("create") && lead();
            case "CatalogItemAnalogService", "ItemSupplierService" ->
                method.equals("add") || method.equals("create") ? lead() && createdItems().contains(args[0]) : false;
            case "ContractService" -> switch (method) {
                case "saveProject" -> args[0] == null ? lead() : project((Long) args[0]);
                case "create", "attach", "revise" -> project((Long) args[0]);
                case "change" -> project((Long) args[0]) && contract((Long) args[1]);
                default -> false;
            };
            case "ProjectService" -> method.equals("create") ? lead() : method.equals("update") && project((Long) args[0]);
            case "ProjectItemService" -> Set.of("create", "update", "delete", "deleteSelected").contains(method) && project((Long) args[0])
                    && (method.equals("create") || ownedContext("item", args, method.equals("deleteSelected")));
            case "ProjectAssemblyService" -> Set.of("create", "update").contains(method) && project((Long) args[0])
                    && (method.equals("create") || ownedContext("assembly", args, false));
            case "ProjectSubsectionService" -> method.equals("resolve")
                    && project(projectOf("assembly", ((ru.yurch.engflow.model.ProjectAssembly) args[0]).getId()));
            case "ProjectItemAnalogReplacementService" ->
                method.equals("replace") && project((Long) args[0]) && ownedContext("item", args, false);
            case "ProcurementService" -> Set
                    .of("bindContract", "create", "createFromConfiguration", "update", "markRfqSent", "cancelRfqSent",
                            "addLine", "addLines", "saveLines", "createWithLines", "updateLineQuantity", "deleteLine", "delete")
                    .contains(method) && project((Long) args[0])
                    && (method.equals("create") || method.equals("createWithLines") || method.equals("createFromConfiguration")
                            || ownedContext("procurement", args, false));
            case "BatchProcurementService" -> method.equals("create") && lead();
            // The RFQ service validates all persisted project scopes inside the write
            // transaction.
            case "RfqService" -> Set.of("saveSignature", "defaultSignature", "deleteSignature").contains(method)
                    || Set.of("prepare", "revise", "register", "claimMail", "recordCopyMarker", "finishMail", "claimCopy", "finishCopy",
                            "releaseUnknown")
                            .contains(method)
                            && lead();
            case "InvoicePaymentMailService" -> method.equals("preview") && lead();
            // Universal letters belong to the authenticated mailbox owner, not to a project
            // role.
            case "UniversalMailService" -> method.equals("preview");
            case "SupplierDeliveryService" -> Set.of("create", "update", "delete").contains(method) && delivery(method, args);
            case "SupplierInvoiceService" -> invoiceOperation(method, args);
            case "TransferActService" -> actOperation(method, args);
            case "MaterialTransferService" ->
                Set.of("create", "update", "deleteSelected", "addItem", "removeItem").contains(method) && (method.equals("create")
                        ? project(((ru.yurch.engflow.model.MaterialTransfer) args[0]).getProject().getId())
                        : method.equals("deleteSelected")
                                ? project((Long) args[0]) && ownedContext("material", args, true)
                                : project(projectOf("material", (Long) args[0])));
            case "LaserCuttingService" ->
                Set.of("create", "update", "delete", "deleteSelected").contains(method) && (method.equals("create")
                        ? project(((ru.yurch.engflow.model.LaserCuttingOrder) args[0]).getProject().getId())
                        : method.equals("deleteSelected")
                                ? project((Long) args[0]) && ownedContext("laser", args, true)
                                : project(projectOf("laser", (Long) args[0])));
            default -> false;
        };
    }

    private boolean ownedContext(String kind, Object[] args, boolean bulk) {
        Long expected = (Long) args[0];
        if (bulk) {
            return args[1] instanceof Collection<?> values && values.stream().allMatch(id -> expected.equals(projectOf(kind, (Long) id)));
        }
        return args.length > 1 && args[1] instanceof Long id && expected.equals(projectOf(kind, id));
    }

    private boolean delivery(String method, Object[] args) {
        return method.equals("create") ? receive() : ownsReceipt((Long) args[2]);
    }

    private boolean invoiceOperation(String method, Object[] args) {
        if (method.equals("confirmPayment")) {
            return pay();
        }
        if (method.equals("setPaymentSubmission")) {
            return invoice((Long) args[0]);
        }
        if (!Set.of("update", "submitForPayment", "deleteFile", "delete", "create", "addLine", "unlink",
                "updateLine", "updateLineQuantity", "deleteLine", "saveLines").contains(method)) {
            return false;
        }
        if (Set.of("update", "submitForPayment", "deleteFile", "delete").contains(method)) {
            Long id = (Long) args[args.length >= 3 && args[2] instanceof Long ? 2 : 0];
            return invoice(id);
        }
        if (!project((Long) args[0]) || !args[0].equals(projectOf("procurement", (Long) args[1]))) {
            return false;
        }
        if (Set.of("updateLine", "updateLineQuantity", "deleteLine").contains(method)) {
            return args[0].equals(projectOf("invoice-line", (Long) args[3]));
        }
        return Set.of("create", "addLine", "unlink", "saveLines").contains(method);
    }

    private boolean actOperation(String method, Object[] args) {
        if (!Set.of("create", "deleteSelected", "addLaserItem", "addConfigurationItem", "addConfigurationItems", "addLaserItems",
                "update", "finalizeAct", "reopen", "delete", "removeItem", "removeItems").contains(method)) {
            return false;
        }
        if (method.equals("create")) {
            return project(((ru.yurch.engflow.model.TransferAct) args[0]).getProject().getId());
        }
        if (method.equals("deleteSelected")) {
            return project((Long) args[0]) && ownedContext("act", args, true);
        }
        Long project = projectOf("act", (Long) args[0]);
        if (!project(project)) {
            return false;
        }
        if (method.equals("addLaserItem")) {
            return project.equals(projectOf("laser-item", (Long) args[1]));
        }
        if (method.equals("addConfigurationItem")) {
            return project.equals(projectOf("allocation", (Long) args[1]));
        }
        if (method.equals("addConfigurationItems") || method.equals("addLaserItems")) {
            String kind = method.equals("addLaserItems") ? "laser-item" : "allocation";
            return project.equals(args[1]) && ((Collection<?>) args[2]).stream().allMatch(id -> project.equals(projectOf(kind, (Long) id)));
        }
        return Set.of("update", "finalizeAct", "reopen", "delete", "removeItem", "removeItems").contains(method);
    }
}
