package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.yurch.engflow.mail.MailAccountService.Settings;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.mail.MailTransport.Prepared;
import ru.yurch.engflow.mail.MailTransport.SmtpResult;
import ru.yurch.engflow.mail.MailTransport.CopyResult;
import ru.yurch.engflow.mail.MailTransport.CopyMarker;
import ru.yurch.engflow.model.MeasurementUnit;
import ru.yurch.engflow.security.AccessService;
import ru.yurch.engflow.security.CurrentUserService;
import ru.yurch.engflow.service.RfqDocuments.Context;
import ru.yurch.engflow.service.RfqDocuments.Recipient;
import ru.yurch.engflow.service.RfqDocuments.Row;

@Service
@Transactional(readOnly = true)
public class RfqService {

    public record Signature(long id, String name, String body, boolean preferred) {
    }

    public enum TemplateCategory {
        SUPPLIER, UNIVERSAL
    }

    public record Template(long id, String name, String purpose, String subject, String body, String preferredFormat, boolean preferred) {
    }

    public record Scope(Long projectId, Long contractId, Long procurementId) {

        public Scope {
            if ((projectId == null) == (contractId == null) || procurementId != null && projectId == null) {
                throw new IllegalArgumentException("Выберите контекст проекта или договора");
            }
        }
    }

    public record Source(long projectId, String projectDesignation, Long contractLineId, String contractNumber, long sourceItemId,
            long catalogId, String designation, String name, String unit, BigDecimal step, BigDecimal maximum, BigDecimal covered,
            String selectionKey, BigDecimal selectedQuantity) {

        public String key() {
            return selectionKey.isEmpty() ? baseKey() : selectionKey;
        }

        public String baseKey() {
            return Objects.toString(contractLineId, "0") + ":" + sourceItemId;
        }

        Source filtered(String key, BigDecimal quantity) {
            return new Source(projectId, projectDesignation, contractLineId, contractNumber, sourceItemId, catalogId, designation,
                    name, unit, step, maximum, covered, key, quantity);
        }

        public boolean additionalByDefault(boolean purchase) {
            return purchase && covered.signum() > 0 && remaining().signum() > 0;
        }

        public BigDecimal suggested(boolean purchase) {
            return additionalByDefault(purchase) ? remaining() : covered.signum() > 0 ? covered.min(selectedQuantity) : selectedQuantity;
        }

        public BigDecimal remaining() {
            return maximum.subtract(covered).max(BigDecimal.ZERO);
        }
    }

    public record Destination(long id, long organizationId, String email, String fullName, String organization) {
    }

    public record Line(long projectId, String projectDesignation, Long contractLineId, String contractNumber, long sourceItemId,
            long catalogId, String designation, String name, String unit, BigDecimal quantity, BigDecimal coverageStart,
            boolean isAdditional) {

        Row external() {
            return new Row(catalogId, designation, name, unit, quantity);
        }
    }

    public record Letter(long id, String email, String contactName, String organizationName, String subjectSource, String bodySource,
            String subject,
            String plainBody, String htmlBody, String state, OffsetDateTime sentAt, String registeredName, long revision,
            String smtpState, String copyState, OffsetDateTime smtpStartedAt, OffsetDateTime copyStartedAt,
            Long senderId, String senderEmail, String senderName, String messageId, String smtpError, String copyError) {

        public boolean sent() {
            return "SENT".equals(state);
        }

        public boolean unknown() {
            return "UNKNOWN".equals(smtpState) || ("SENDING".equals(smtpState) && stale(smtpStartedAt));
        }

        public boolean sending() {
            return "SENDING".equals(smtpState) && !unknown();
        }

        public boolean editable() {
            return !sent() && ("NONE".equals(smtpState) || "ERROR".equals(smtpState));
        }

        public boolean manualSelectable() {
            return !sent() && !sending();
        }

        public boolean copyRetry() {
            return "SENT".equals(smtpState) && ("PENDING".equals(copyState) || "ERROR".equals(copyState)
                    || "SAVING".equals(copyState) && stale(copyStartedAt));
        }

        public String sendingLabel() {
            if (sent()) {
                return "SENT".equals(smtpState) ? "Отправлено через SMTP" : "Отмечено вручную";
            }
            if (unknown()) {
                return "Результат отправки не подтверждён";
            }
            if (sending()) {
                return "Отправляется";
            }
            return "ERROR".equals(smtpState) || "ERROR".equals(state) ? "Ошибка отправки" : "Подготовлено";
        }

        public String copyLabel() {
            return switch (copyState) {
                case "DISABLED" -> "Сохранение копии отключено";
                case "PENDING" -> "Копия ещё не сохранена";
                case "SAVING" -> stale(copyStartedAt) ? "Не удалось подтвердить сохранение копии" : "Сохранение копии";
                case "SAVED" -> "Копия в папке «Отправленные»";
                case "ERROR" -> "Отправлено. Не удалось сохранить копию";
                default -> "";
            };
        }
    }

    public record Head(long id, Long procurementId, String format, OffsetDateTime createdAt, String authorName, String signature,
            String fileKey, String fileName, boolean numbered, long authorId) {
    }

    public record Draft(Head head, List<Line> lines, List<Letter> letters) {

        public Map<String, String> hints(Letter letter) {
            var c = context(lines, head.authorName(), head.signature(), head.createdAt().toLocalDate());
            return RfqDocuments.hints(letter.contactName(), letter.organizationName(), c, external(), head.numbered());
        }

        public boolean hasUnsent() {
            return letters.stream().anyMatch(Letter::manualSelectable);
        }

        public List<Row> external() {
            return RfqDocuments.aggregate(lines.stream().map(Line::external).toList());
        }
    }

    public record Preparation(Long id, RfqDocuments.Letter preview) {
    }

    public record Selection(String key, BigDecimal quantity, boolean additional) {
    }

    public record Address(String email, String name, Long contactId) {
    }

    public record Command(Scope scope, List<Selection> selection, List<Address> addresses, String pasted, long templateId,
            String format, String subject, String body, Long signatureId) {

        public Command(
                Scope scope,
                List<Selection> selection,
                List<Address> addresses,
                String pasted,
                long templateId,
                String format,
                String subject,
                String body) {
            this(scope, selection, addresses, pasted, templateId, format, subject, body, null);
        }
    }

    public record Entry(long id, OffsetDateTime createdAt, String authorName, String subject, long products, long recipients, long sent,
            long smtpSent, long errors, long unconfirmed, long copyErrors) {

        public long manualSent() {
            return sent - smtpSent;
        }
    }

    public record Download(String name, Resource resource) {
    }

    private static final String TEMPLATES = """
            select t.*,case when d.template_id=t.id then true else false end preferred from rfq_templates t
            join rfq_defaults d on d.purpose=t.category where t.category=? and not t.archived
            """;
    private static final String SOURCE = """
            select p.id project_id,p.designation project_designation,l.id contract_line_id,c.number contract_number,
             i.id source_item_id,b.id catalog_id,b.designation,b.name,mu.name unit,mu.quantity_step step,
             coalesce(q.requested_quantity,n.qty*coalesce(l.quantity,1)) maximum,
             case when q.id is not null then least(q.rfq_covered,q.requested_quantity) else coalesce(v.covered,0) end covered,
             '' selection_key,coalesce(q.requested_quantity,n.qty*coalesce(l.quantity,1)) selected_quantity
            from project_items i join projects p on p.id=i.project_id join catalog_items b on b.id=i.catalog_item_id
            join measurement_units mu on mu.id=b.measurement_unit_id
            join (select project_item_id,sum(quantity) qty from project_item_allocations group by project_item_id) n
              on n.project_item_id=i.id
            left join contract_lines l on l.id=:line and l.project_id=p.id
            left join contracts c on c.id=l.contract_id
            left join procurement_lines q on q.procurement_id=:order and q.project_item_id=i.id
            left join rfq_demand_coverage v on v.project_item_id=i.id and v.contract_line_id=l.id
            where i.id=:item
            """;
    private final JdbcTemplate db;
    private final JdbcClient sql;
    private final AccessService access;
    private final CurrentUserService users;
    private final FileStorageService storage;
    private final MailTransport mail;
    private final ProcurementRequestState requestState;

    public RfqService(
            JdbcTemplate db,
            AccessService access,
            CurrentUserService users,
            FileStorageService storage,
            MailTransport mail,
            ProcurementRequestState requestState) {
        this.requestState = requestState;
        this.db = db;
        this.sql = JdbcClient.create(db);
        this.access = access;
        this.users = users;
        this.storage = storage;
        this.mail = mail;
    }

    private void engineer() {
        if (!access.admin() && !access.lead()) {
            throw new AccessDeniedException("Только для администратора или ведущего инженера");
        }
    }

    private void project(long id) {
        engineer();
        if (!access.project(id)) {
            throw new AccessDeniedException("Нет полномочий по проекту");
        }
    }

    private void scope(Scope s) {
        engineer();
        if (s.projectId() != null) {
            project(s.projectId());
        } else if (!access.contract(s.contractId())) {
            throw new AccessDeniedException("Нужны полномочия по всем проектам договора");
        }
        if (s.procurementId() != null
                && db.queryForObject("select count(*) from procurements where id=? and project_id=? and deleted_at is null",
                        Long.class, s.procurementId(), s.projectId()) != 1) {
            throw new IllegalArgumentException("Неверная закупка");
        }
    }

    public List<Template> templates() {
        engineer();
        return templates(TemplateCategory.SUPPLIER);
    }

    public List<Template> universalTemplates() {
        users.require();
        return templates(TemplateCategory.UNIVERSAL);
    }

    private List<Template> templates(TemplateCategory category) {
        return sql.sql(TEMPLATES + " order by preferred desc,t.id").param(category.name()).query(Template.class).list();
    }

    public List<Signature> signatures() {
        return sql.sql("""
                select id,name,body,case when default_for_user is not null then true else false end preferred
                from rfq_signatures where user_id=? order by preferred desc,id
                """).param(users.require().id()).query(Signature.class).list();
    }

    public String signature() {
        return signature(null);
    }

    public String signature(Long selection) {
        if (selection != null && selection == 0) {
            return "";
        }
        var values = signatures();
        if (selection == null) {
            return values.stream().filter(Signature::preferred).map(Signature::body).findFirst().orElse("");
        }
        return values.stream().filter(s -> s.id() == selection).map(Signature::body).findFirst()
                .orElseThrow(() -> new AccessDeniedException("Подпись не принадлежит текущему пользователю"));
    }

    private long lockSignatureOwner() {
        long userId = users.require().id();
        db.queryForObject("select id from app_users where id=? for update", Long.class, userId);
        return userId;
    }

    private void requireSignatureOwner(long id, long userId) {
        if (db.queryForObject("select count(*) from rfq_signatures where id=? and user_id=?", Long.class, id, userId) != 1) {
            throw new AccessDeniedException("Подпись не принадлежит текущему пользователю");
        }
    }

    private void assignDefault(long id, long userId) {
        db.update("update rfq_signatures set default_for_user=null where default_for_user=?", userId);
        db.update("update rfq_signatures set default_for_user=? where id=? and user_id=?", userId, id, userId);
    }

    @Transactional
    public long saveSignature(Long id, String name, String body, boolean preferred) {
        if (name.isBlank() || name.length() > 150 || body.isBlank() || body.length() > 8000) {
            throw new IllegalArgumentException("Проверьте название и текст подписи");
        }
        long userId = lockSignatureOwner();
        if (id == null) {
            id = insert("insert into rfq_signatures(user_id,name,body) values (?,?,?)", userId, name.strip(), body);
        } else {
            requireSignatureOwner(id, userId);
            db.update("update rfq_signatures set name=?,body=? where id=? and user_id=?", name.strip(), body, id, userId);
        }
        if (preferred) {
            assignDefault(id, userId);
        } else {
            db.update("update rfq_signatures set default_for_user=null where id=? and user_id=?", id, userId);
        }
        return id;
    }

    @Transactional
    public void defaultSignature(long id) {
        long userId = lockSignatureOwner();
        requireSignatureOwner(id, userId);
        assignDefault(id, userId);
    }

    @Transactional
    public void deleteSignature(long id) {
        long userId = lockSignatureOwner();
        requireSignatureOwner(id, userId);
        db.update("delete from rfq_signatures where id=? and user_id=?", id, userId);
    }

    private void lockTemplateDefault(TemplateCategory category) {
        db.queryForObject("select purpose from rfq_defaults where purpose=? for update", String.class, category.name());
    }

    @Transactional
    public long saveTemplate(Long id, String name, String purpose, String subject, String body, String format, boolean preferred) {
        return saveTemplate(id, name, purpose, subject, body, format, preferred, TemplateCategory.SUPPLIER);
    }

    @Transactional
    public long saveTemplate(
            Long id,
            String name,
            String purpose,
            String subject,
            String body,
            String format,
            boolean preferred,
            TemplateCategory category) {
        if (!access.admin()) {
            throw new AccessDeniedException("Шаблоны изменяет администратор");
        }
        if (category == TemplateCategory.UNIVERSAL) {
            UniversalLetterComposer.validate(subject, body);
        } else {
            RfqDocuments.validate(subject, body);
        }
        if (name.isBlank() || name.length() > 150 || purpose.isBlank() || purpose.length() > 255
                || !List.of("HTML", "XLSX").contains(format) || category == TemplateCategory.UNIVERSAL && !format.equals("HTML")) {
            throw new IllegalArgumentException("Проверьте название, назначение и формат");
        }
        lockTemplateDefault(category);
        if (id == null) {
            id = insert("insert into rfq_templates(name,purpose,subject,body,preferred_format,category) values (?,?,?,?,?,?)",
                    name, purpose, subject, body, format, category.name());
        } else if (db.update("""
                update rfq_templates set name=?,purpose=?,subject=?,body=?,preferred_format=?
                where id=? and category=? and not archived
                """, name, purpose, subject, body, format, id, category.name()) != 1) {
            throw new IllegalArgumentException("Шаблон не найден в выбранной категории");
        }
        if (preferred) {
            db.update("update rfq_defaults set template_id=? where purpose=?", id, category.name());
        } else if (category == TemplateCategory.UNIVERSAL) {
            db.update("update rfq_defaults set template_id=null where purpose=? and template_id=?", category.name(), id);
        }
        return id;
    }

    @Transactional
    public void deleteTemplate(long id) {
        deleteTemplate(id, TemplateCategory.SUPPLIER);
    }

    @Transactional
    public void deleteTemplate(long id, TemplateCategory category) {
        if (!access.admin()) {
            throw new AccessDeniedException("Шаблоны изменяет администратор");
        }
        lockTemplateDefault(category);
        var values = templates(category);
        var current = values.stream().filter(t -> t.id() == id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Шаблон не найден в выбранной категории"));
        Long replacement = values.stream().filter(t -> t.id() != id).map(Template::id).findFirst().orElse(null);
        if (replacement == null && category == TemplateCategory.SUPPLIER) {
            throw new IllegalArgumentException("Нельзя удалить последний шаблон");
        }
        if (current.preferred()) {
            db.update("update rfq_defaults set template_id=? where purpose=?", replacement, category.name());
        }
        // Keep the referenced template identity for historical requests.
        db.update("update rfq_templates set archived=true where id=? and category=?", id, category.name());
    }

    public String purchaseSupplier(Scope selection) {
        scope(selection);
        if (selection.procurementId() == null) {
            return "";
        }
        return db.queryForObject("""
                select coalesce(o.short_name,o.name) from procurements p join organizations o on o.id=p.supplier_id where p.id=?
                """, String.class, selection.procurementId());
    }

    public List<Destination> contacts(Long procurement) {
        engineer();
        return activeContacts(procurement);
    }

    public List<Destination> universalContacts() {
        users.require();
        return activeContacts(null);
    }

    private List<Destination> activeContacts(Long procurement) {
        return sql.sql("""
                select c.id,c.organization_id,c.email,c.full_name,coalesce(o.short_name,o.name) organization from contacts c
                join organizations o on o.id=c.organization_id where o.archived_at is null and c.email is not null and trim(c.email)<>''
                order by case when o.id=(select supplier_id from procurements where id=?) then 0 else 1 end,o.name,c.full_name
                """).param(Objects.requireNonNullElse(procurement, 0L)).query(Destination.class).list();
    }

    public List<Source> sources(Scope scope, List<String> keys) {
        scope(scope);
        if (scope.procurementId() != null) {
            var allowed = sql.sql("""
                    select concat(coalesce(p.contract_line_id,0),':',q.project_item_id) from procurement_lines q
                    join procurements p on p.id=q.procurement_id where p.id=? order by q.id
                    """).param(scope.procurementId()).query(String.class).list();
            if (keys == null || keys.isEmpty()) {
                keys = allowed;
            } else if (!allowed.containsAll(keys)) {
                throw new IllegalArgumentException("Строка не входит в закупку");
            }
        }
        if (keys == null || keys.isEmpty()) {
            throw new IllegalArgumentException("Сначала выберите изделия");
        }
        List<Source> rows = new ArrayList<>();
        for (String key : keys.stream().distinct().toList()) {
            if (!key.matches("[0-9]+:[1-9][0-9]*(:[1-9][0-9]*(\\.[1-9][0-9]*)*)?")) {
                throw new IllegalArgumentException("Неверная выбранная строка");
            }
            String[] parts = key.split(":");
            long line = Long.parseLong(parts[0]);
            var row = sql.sql(SOURCE).param("line", line).param("item", Long.parseLong(parts[1]))
                    .param("order", Objects.requireNonNullElse(scope.procurementId(), 0L)).query(Source.class).optional()
                    .orElseThrow(() -> new IllegalArgumentException("Изделие больше не доступно"));
            project(row.projectId());
            if (!(parts[0] + ":" + parts[1]).equals(row.baseKey()) || scope.projectId() != null && scope.projectId() != row.projectId()
                    || scope.contractId() != null && (line == 0 || db.queryForObject(
                            "select count(*) from contract_lines where id=? and contract_id=?", Long.class, line, scope.contractId()) != 1)
                    || line != 0 && db.queryForObject("select count(*) from contract_lines where id=? and status='ACTIVE'", Long.class,
                            line) != 1) {
                throw new IllegalArgumentException("Строка не входит в выбранный контекст");
            }
            if (parts.length == 3 && scope.procurementId() == null) {
                var ids = java.util.Arrays.stream(parts[2].split("\\.")).map(Long::valueOf).distinct().toList();
                var selected = sql.sql("""
                        select a.quantity*coalesce((select quantity from contract_lines where id=:line),1)
                        from project_item_allocations a where a.project_item_id=:item and a.id in (:ids)
                        """).param("line", line).param("item", row.sourceItemId()).param("ids", ids).query(BigDecimal.class).list();
                if (selected.size() != ids.size()) {
                    throw new IllegalArgumentException("Распределения комплектации изменились. Обновите список позиций");
                }
                row = row.filtered(key, selected.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
            }
            rows.add(row);
        }
        if (rows.stream().map(Source::baseKey).distinct().count() != rows.size()) {
            throw new IllegalArgumentException("Не допускается повторно выбирать одну потребность");
        }
        return rows;
    }

    public List<Recipient> universalRecipients(List<Address> addresses, String pasted) {
        users.require();
        if (addresses != null && addresses.size() > UniversalLetterComposer.MAX_RECIPIENTS) {
            throw new IllegalArgumentException("Слишком большой список получателей");
        }
        return UniversalLetterComposer.recipients(resolveAddresses(addresses == null ? List.of() : addresses), pasted);
    }

    private List<Recipient> recipients(Command cmd) {
        return RfqDocuments.recipients(resolveAddresses(cmd.addresses()), cmd.pasted());
    }

    private List<Recipient> resolveAddresses(List<Address> addresses) {
        var entries = new ArrayList<Recipient>();
        for (var a : addresses) {
            if (a.contactId() == null) {
                if (!RfqDocuments.clean(a.email()).isEmpty() || !RfqDocuments.clean(a.name()).isEmpty()) {
                    entries.add(new Recipient(a.email(), a.name(), null, null, ""));
                }
            } else {
                var contact = sql.sql("""
                        select c.id,c.organization_id,c.email,c.full_name,coalesce(o.short_name,o.name) organization from contacts c
                        join organizations o on o.id=c.organization_id where c.id=? and o.archived_at is null
                        """).param(a.contactId()).query(Destination.class).optional()
                        .orElseThrow(() -> new IllegalArgumentException("Выбранный контакт больше недоступен"));
                entries.add(new Recipient(contact.email(), a.name() == null ? contact.fullName() : a.name(), contact.id(),
                        contact.organizationId(), contact.organization()));
            }
        }
        return entries;
    }

    private long insert(String statement, Object... args) {
        var holder = new GeneratedKeyHolder();
        db.update(connection -> {
            PreparedStatement s = connection.prepareStatement(statement, new String[]{"id"});
            for (int i = 0; i < args.length; i++) {
                s.setObject(i + 1, args[i]);
            }
            return s;
        }, holder);
        return Objects.requireNonNull(holder.getKey()).longValue();
    }

    @Transactional
    public Preparation prepare(Command cmd) {
        if (cmd.selection() == null || cmd.selection().isEmpty()) {
            throw new IllegalArgumentException("Выберите изделия");
        }
        var keys = cmd.selection().stream().map(Selection::key).toList();
        var available = sources(cmd.scope(), keys);
        if (available.size() != keys.size()) {
            throw new IllegalArgumentException("Повторяющаяся строка");
        }
        String supplier = purchaseSupplier(cmd.scope());
        var recipients = recipients(cmd).stream()
                .map(r -> r.supplier().isBlank() && !supplier.isEmpty()
                        ? new Recipient(r.email(), r.name(), r.contactId(), r.organizationId(), supplier)
                        : r)
                .toList();
        if (templates().stream().noneMatch(t -> t.id() == cmd.templateId())) {
            throw new IllegalArgumentException("Выберите шаблон");
        }
        var lines = new ArrayList<Line>();
        for (int i = 0; i < keys.size(); i++) {
            var pick = cmd.selection().get(i);
            var s = available.get(i);
            BigDecimal q = pick.quantity();
            boolean extra = pick.additional() && (s.contractLineId() != null || cmd.scope().procurementId() != null);
            BigDecimal start = extra ? s.covered() : BigDecimal.ZERO;
            if (q == null || q.signum() <= 0 || !MeasurementUnit.matchesStep(q, s.step())
                    || q.add(start).compareTo(s.maximum()) > 0) {
                throw new IllegalArgumentException("Количество превышает доступную потребность или неверно задано");
            }
            if (!extra && cmd.scope().procurementId() == null && s.covered().signum() > 0 && q.compareTo(s.covered()) > 0) {
                throw new IllegalArgumentException("Для новой части потребности выберите «Дополнительно»");
            }
            lines.add(
                    new Line(s.projectId(), s.projectDesignation(), s.contractLineId(), s.contractNumber(), s.sourceItemId(), s.catalogId(),
                            s.designation(), s.name(), s.unit(), q, start, extra));
        }
        var actor = users.require();
        var context = context(lines, actor.fullName(), signature(cmd.signatureId()), LocalDate.now());
        var external = RfqDocuments.aggregate(lines.stream().map(Line::external).toList());
        if (recipients.isEmpty()) {
            var preview = RfqDocuments.render(cmd.subject(), cmd.body(), cmd.format(), "", supplier, context, external);
            return new Preparation(null, preview);
        }
        var documents = recipients.stream().map(r -> RfqDocuments.render(cmd.subject(), cmd.body(), cmd.format(), r, context, external))
                .toList();
        long request = insert("""
                insert into supplier_requests(procurement_id,template_id,format,author_id,author_name,signature,numbered)
                values (?,?,?,?,?,?,true)
                """, cmd.scope().procurementId(), cmd.templateId(), cmd.format(), actor.id(), actor.fullName(), context.signature());
        for (var l : lines) {
            db.update(
                    """
                            insert into supplier_request_lines(request_id,project_id,project_designation,contract_line_id,contract_number,
                             source_item_id,catalog_id,designation,name,unit,quantity,coverage_start,is_additional,
                             procurement_line_ref,measurement_unit_id)
                            values (?,?,?,?,?,?,?,?,?,?,?,?,?,
                              (select id from procurement_lines where procurement_id=? and project_item_id=?),
                              (select measurement_unit_id from catalog_items where id=?))
                            """,
                    request, l.projectId(), l.projectDesignation(), l.contractLineId(), l.contractNumber(), l.sourceItemId(), l.catalogId(),
                    l.designation(), l.name(), l.unit(), l.quantity(), l.coverageStart(), l.isAdditional(),
                    cmd.scope().procurementId(), l.sourceItemId(), l.catalogId());
        }
        for (int i = 0; i < recipients.size(); i++) {
            var r = recipients.get(i);
            var d = documents.get(i);
            db.update("""
                    insert into supplier_request_letters(request_id,email,contact_name,organization_name,organization_id,contact_id,
                    subject_source,body_source,subject,plain_body,html_body,state) values (?,?,?,?,?,?,?,?,?,?,?,'READY')
                    """, request, r.email(), r.name(), r.supplier(), r.organizationId(), r.contactId(), cmd.subject(), cmd.body(),
                    d.subject(), d.plain(), d.html());
        }
        if (cmd.format().equals("XLSX")) {
            storeAttachment(request, lines, external, context.date());
        }
        return new Preparation(request, null);
    }

    private void storeAttachment(long request, List<Line> lines, List<Row> external, LocalDate date) {
        var projects = lines.stream().map(Line::projectId).distinct().toList();
        String base = "Запрос_" + date;
        List<String> dirs = projects.size() == 1 ? List.of(lines.getFirst().projectDesignation(), "Запросы") : List.of("Запросы");
        var file = storage.storeGenerated(RfqDocuments.workbook(external), base + ".xlsx", RfqDocuments.MIME,
                projects.size() == 1 ? "projects" : "shared", dirs, base);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storage.delete(file.storageKey());
                }
            }
        });
        db.update("update supplier_requests set file_key=?,file_name=? where id=?", file.storageKey(), file.displayFileName(), request);
    }

    private static Context context(List<Line> lines, String author, String signature, LocalDate day) {
        String projects = String.join(", ", lines.stream().map(Line::projectDesignation).distinct().toList());
        String contracts = String.join(", ", lines.stream().map(Line::contractNumber).filter(Objects::nonNull).distinct().toList());
        return new Context(projects, contracts, author, signature, day);
    }

    private void access(long request) {
        engineer();
        var ids = db.queryForList("select distinct project_id from supplier_request_lines where request_id=?", Long.class, request);
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("Запрос не найден");
        }
        ids.forEach(this::project);
    }

    public Draft draft(long id) {
        access(id);
        var head = sql.sql("select * from supplier_requests where id=?").param(id).query(Head.class).single();
        var lines = sql.sql("select * from supplier_request_lines where request_id=? order by id").param(id).query(Line.class).list();
        var letters = sql.sql("select * from supplier_request_letters where request_id=? order by id").param(id).query(Letter.class).list();
        return new Draft(head, lines, letters);
    }

    private void lock(long id) {
        access(id);
        db.queryForObject("select id from supplier_requests where id=? for update", Long.class, id);
        access(id);
        expirePending(id);
    }

    private static boolean stale(OffsetDateTime started) {
        return started != null && started.isBefore(OffsetDateTime.now().minusMinutes(15));
    }

    private void expirePending(long id) {
        var before = OffsetDateTime.now().minusMinutes(15);
        db.update("""
                update supplier_request_letters set smtp_state='UNKNOWN',smtp_error='Отправка прервана; проверьте почтовый ящик'
                where request_id=? and smtp_state='SENDING' and smtp_started_at<?
                """, id, before);
        db.update("""
                update supplier_request_letters set copy_state='ERROR',copy_error='Сохранение копии не подтверждено'
                where request_id=? and copy_state='SAVING' and copy_started_at<?
                """, id, before);
    }

    @Transactional
    public void revise(long id, long letter, String subject, String body) {
        lock(id);
        var draft = draft(id);
        var m = draft.letters().stream().filter(l -> l.id() == letter && l.editable()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Отправленное письмо изменять нельзя"));
        var h = draft.head();
        var doc = RfqDocuments.render(subject, body, h.format(),
                new Recipient(m.email(), m.contactName(), null, null, m.organizationName()),
                context(draft.lines(), h.authorName(), h.signature(), h.createdAt().toLocalDate()), draft.external(), h.numbered());
        db.update(
                """
                        update supplier_request_letters set subject_source=?,body_source=?,subject=?,plain_body=?,html_body=?,
                        revision=revision+1 where id=?
                        """,
                subject, body, doc.subject(), doc.plain(), doc.html(), letter);
    }

    @Transactional
    public void register(long id, Collection<Long> letters) {
        register(id, letters, null, false);
    }

    @Transactional
    public void register(long id, Collection<Long> letters, Map<Long, Long> revisions, boolean verifiedUnknown) {
        lock(id);
        var draft = draft(id);
        if (letters == null || letters.isEmpty() || !draft.letters().stream().map(Letter::id).toList().containsAll(letters)) {
            throw new IllegalArgumentException("Выберите письма этого запроса");
        }
        // Confirming an ambiguous SMTP result records what actually happened, even if
        // the purchase changed meanwhile.
        boolean resolvingOnly = verifiedUnknown && draft.letters().stream().filter(m -> letters.contains(m.id()))
                .allMatch(m -> m.unknown() || m.sent());
        if (!resolvingOnly) {
            validateCoverage(draft);
        }
        var actor = users.require();
        for (var letter : draft.letters()) {
            if (!letters.contains(letter.id())) {
                continue;
            }
            if (letter.sent()) {
                if (revisions != null && "SENT".equals(letter.smtpState())) {
                    throw new IllegalArgumentException("Письмо уже отправлено через SMTP. Ручная отметка не нужна");
                }
                continue;
            }
            if (letter.sending()) {
                throw new IllegalArgumentException("Письмо отправляется. Дождитесь окончания операции");
            }
            if (revisions != null && !Objects.equals(revisions.get(letter.id()), letter.revision())) {
                throw new IllegalArgumentException("Письмо изменилось. Обновите предпросмотр");
            }
            if (letter.unknown() && !verifiedUnknown) {
                throw new IllegalArgumentException("Проверьте результат предыдущей SMTP-отправки и подтвердите отправку вручную");
            }
            int changed = db.update("""
                    update supplier_request_letters set state='SENT',sent_at=current_timestamp,
                    registered_by=?,registered_name=?,revision=revision+1
                    where request_id=? and id=? and state<>'SENT' and smtp_state<>'SENDING'
                    """, actor.id(), actor.fullName(), id, letter.id());
            if (changed == 1) {
                requestState.confirmed(id, letter.id(), false, actor);
            }
        }
    }

    private void validateCoverage(Draft draft) {
        Long procurement = draft.head().procurementId();
        if (procurement != null) {
            // Serialize submission/SMTP claim with procurement line edits, including
            // preliminary purchases.
            if (db.queryForList("select id from procurements where id=? and deleted_at is null for update",
                    Long.class, procurement).isEmpty()) {
                throw new IllegalArgumentException("Закупка изменилась. Подготовьте новый запрос");
            }
            Long invalid = db.queryForObject("""
                    select count(*) from supplier_request_lines s where s.request_id=? and not exists(
                       select 1 from procurement_lines l join procurements p on p.id=l.procurement_id
                       join project_items i on i.id=l.project_item_id where p.id=? and l.project_item_id=s.source_item_id
                       and i.catalog_item_id=s.catalog_id and coalesce(p.contract_line_id,0)=coalesce(s.contract_line_id,0)
                       and l.id=s.procurement_line_ref and l.requested_quantity>=s.coverage_start+s.quantity)
                    """, Long.class, draft.head().id(), procurement);
            if (invalid != null && invalid > 0) {
                throw new IllegalArgumentException("Состав или количество в закупке изменились. Подготовьте новый запрос");
            }
            if (draft.letters().stream().noneMatch(Letter::sent) && Boolean.TRUE.equals(db.queryForObject("""
                    select exists(select 1 from supplier_request_lines s join procurement_lines l on l.id=s.procurement_line_ref
                      where s.request_id=? and s.is_additional and s.coverage_start<>l.rfq_covered)
                    """, Boolean.class, draft.head().id()))) {
                throw new IllegalArgumentException("Покрытие закупки изменилось. Подготовьте новый дополнительный запрос");
            }
            return;
        }
        if (draft.letters().stream().noneMatch(Letter::sent)) {
            for (var line : draft.lines().stream().sorted(Comparator.comparingLong(Line::sourceItemId)).toList()) {
                if (line.contractLineId() != null) {
                    var catalog = db.queryForList("select catalog_item_id from project_items where id=? for update", Long.class,
                            line.sourceItemId());
                    if (!catalog.equals(List.of(line.catalogId()))) {
                        throw new IllegalArgumentException("Состав изменился. Подготовьте новый запрос");
                    }
                    if (line.isAdditional()) {
                        var coverage = db.queryForObject("""
                                select coalesce(max(covered),0) from rfq_demand_coverage where contract_line_id=? and project_item_id=?
                                """, BigDecimal.class, line.contractLineId(), line.sourceItemId());
                        if (coverage.compareTo(line.coverageStart()) != 0) {
                            throw new IllegalArgumentException("Покрытие потребности изменилось. Подготовьте новый дополнительный запрос");
                        }
                    }
                }
            }
        }
    }

    public record Attempt(long revision, Prepared prepared, CopyMarker marker) {

        public Attempt(long revision, Prepared prepared) {
            this(revision, prepared, null);
        }
    }

    private Letter ownLetter(Draft draft, long letterId, Settings settings) {
        long userId = users.require().id();
        if (settings.userId() != userId || draft.head().authorId() != userId) {
            throw new AccessDeniedException("Отправлять можно только собственный подготовленный запрос");
        }
        return draft.letters().stream().filter(m -> m.id() == letterId).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Письмо не принадлежит запросу"));
    }

    @Transactional
    public Attempt claimMail(long id, long letterId, long revision, Settings settings) {
        lock(id);
        var draft = draft(id);
        var letter = ownLetter(draft, letterId, settings);
        if (!letter.editable() || letter.revision() != revision) {
            return null;
        }
        validateCoverage(draft);
        Prepared prepared;
        try {
            prepared = prepareMail(draft, letter, settings);
        } catch (IllegalArgumentException ex) {
            db.update("""
                    update supplier_request_letters set revision=revision+1,smtp_state='ERROR',state='ERROR',
                    smtp_error='Не удалось сформировать MIME-письмо. Проверьте адрес, заголовок и вложение',
                    copy_state='NONE',copy_error=null,sender_id=?,sender_email=?,sender_name=?,message_id=null,mime_snapshot=null,
                    copy_uid_validity=null,copy_uid_next=null,copy_folder=null,copy_mailbox_token=null
                    where request_id=? and id=?
                    """, settings.userId(), settings.email(), settings.senderName(), id, letterId);
            return null;
        }
        db.update("""
                update supplier_request_letters set revision=revision+1,smtp_state='SENDING',smtp_started_at=current_timestamp,
                smtp_error=null,copy_state='NONE',copy_error=null,copy_started_at=null,sender_id=?,sender_email=?,sender_name=?,
                message_id=?,mime_snapshot=?,copy_uid_validity=null,copy_uid_next=null,copy_folder=null,copy_mailbox_token=null,
                rfq_claim_generation=(select rfq_generation from procurements where id=?)
                where request_id=? and id=?
                """, settings.userId(), settings.email(), settings.senderName(), prepared.messageId(), prepared.mime(),
                draft.head().procurementId(), id, letterId);
        return new Attempt(revision + 1, prepared);
    }

    @Transactional
    public boolean recordCopyMarker(long id, long letterId, long revision, CopyMarker marker) {
        lock(id);
        return db.update("""
                update supplier_request_letters set copy_uid_validity=?,copy_uid_next=?,copy_folder=?,copy_mailbox_token=?
                where request_id=? and id=? and revision=? and sender_id=? and smtp_state='SENDING'
                """, marker.uidValidity(), marker.nextUid(), marker.folder(), marker.mailboxToken(), id, letterId, revision,
                users.require().id()) == 1;
    }

    private Prepared prepareMail(Draft draft, Letter letter, Settings settings) {
        MailTransport.Attachment attachment = null;
        if ("XLSX".equals(draft.head().format())) {
            var stored = download(draft.head().id());
            try (var stream = stored.resource().getInputStream()) {
                attachment = new MailTransport.Attachment(stored.name(), RfqDocuments.MIME, stream.readAllBytes());
            } catch (java.io.IOException e) {
                throw new IllegalArgumentException("Вложение недоступно");
            }
        }
        return mail.prepare(settings, new MailTransport.Envelope(letter.email(), letter.contactName(), letter.subject(),
                letter.plainBody(), letter.htmlBody(), attachment));
    }

    @Transactional
    public boolean finishMail(long id, long letterId, long revision, SmtpResult result, boolean saveSent) {
        lock(id);
        var actor = users.require();
        if ("SENT".equals(result.status().name())) {
            boolean confirmed = db.update("""
                    update supplier_request_letters set smtp_state='SENT',state='SENT',sent_at=current_timestamp,
                    registered_by=?,registered_name=?,smtp_error=null,copy_state=?
                    where request_id=? and id=? and revision=? and sender_id=? and smtp_state in ('SENDING','UNKNOWN')
                    """, actor.id(), actor.fullName(), saveSent ? "PENDING" : "DISABLED", id, letterId, revision, actor.id()) == 1;
            if (confirmed) {
                requestState.confirmed(id, letterId, true, actor);
            }
            return confirmed;
        }
        return db.update("""
                update supplier_request_letters set smtp_state=?,state=case when state='SENT' then state else 'ERROR' end,smtp_error=?
                where request_id=? and id=? and revision=? and sender_id=? and smtp_state in ('SENDING','UNKNOWN')
                """, result.status().name(), safeError(result.error()), id, letterId, revision, actor.id()) == 1;
    }

    @Transactional
    public Attempt claimCopy(long id, long letterId, long revision, Settings settings) {
        lock(id);
        var letter = ownLetter(draft(id), letterId, settings);
        if (!letter.copyRetry() || letter.revision() != revision) {
            return null;
        }
        if (!settings.email().equalsIgnoreCase(letter.senderEmail()) || !Objects.equals(letter.senderId(), settings.userId())) {
            throw new IllegalArgumentException("Для восстановления копии подключите исходный почтовый аккаунт");
        }
        CopyMarker marker = db.queryForObject("""
                select copy_uid_validity,copy_uid_next,copy_folder,copy_mailbox_token from supplier_request_letters where id=?
                """, (rs, row) -> rs.getObject("copy_uid_validity") == null
                ? null
                : new CopyMarker(rs.getString("copy_folder"), rs.getLong("copy_uid_validity"), rs.getLong("copy_uid_next"),
                        rs.getString("copy_mailbox_token")),
                letterId);
        byte[] mime = db.queryForObject("select mime_snapshot from supplier_request_letters where id=?", byte[].class, letterId);
        if (mime == null || mime.length == 0) {
            throw new IllegalArgumentException("Исходное MIME-письмо недоступно");
        }
        db.update("""
                update supplier_request_letters set revision=revision+1,copy_state='SAVING',copy_started_at=current_timestamp,
                copy_error=null where id=? and request_id=?
                """, letterId, id);
        return new Attempt(revision + 1, new Prepared(letter.messageId(), mime), marker);
    }

    @Transactional
    public void finishCopy(long id, long letterId, long revision, CopyResult result) {
        lock(id);
        db.update("""
                update supplier_request_letters set copy_state=?,copy_error=?
                where request_id=? and id=? and revision=? and sender_id=? and smtp_state='SENT' and copy_state in ('SAVING','ERROR')
                """, result.status().name(), safeError(result.error()), id, letterId, revision, users.require().id());
    }

    @Transactional
    public void releaseUnknown(long id, long letterId, long revision) {
        lock(id);
        var draft = draft(id);
        if (draft.head().authorId() != users.require().id()) {
            throw new AccessDeniedException("Нельзя повторить чужое письмо");
        }
        db.update("""
                update supplier_request_letters set revision=revision+1,smtp_state='ERROR',
                smtp_error='Пользователь подтвердил отсутствие отправки'
                where request_id=? and id=? and revision=? and smtp_state='UNKNOWN' and state<>'SENT'
                """, id, letterId, revision);
    }

    private static String safeError(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 512 ? value : value.substring(0, 512);
    }

    public List<Entry> history(Scope s) {
        scope(s);
        var query = sql
                .sql("""
                        select r.id,r.created_at,r.author_name,
                         (select min(m.subject) from supplier_request_letters m where m.request_id=r.id) subject,
                         (select count(distinct catalog_id) from supplier_request_lines t where t.request_id=r.id) products,
                         (select count(*) from supplier_request_letters m where m.request_id=r.id) recipients,
                         (select count(*) from supplier_request_letters m where m.request_id=r.id and state='SENT') sent,
                         (select count(*) from supplier_request_letters m where m.request_id=r.id
                          and state='SENT' and smtp_state='SENT') smtp_sent,
                         (select count(*) from supplier_request_letters m where m.request_id=r.id
                          and state<>'SENT' and smtp_state='ERROR') errors,
                         (select count(*) from supplier_request_letters m where m.request_id=r.id and state<>'SENT'
                          and (smtp_state='UNKNOWN' or smtp_state='SENDING' and smtp_started_at<:stale)) unconfirmed,
                         (select count(*) from supplier_request_letters m where m.request_id=r.id
                          and (copy_state='ERROR' or copy_state='SAVING' and copy_started_at<:stale)) copy_errors
                        from supplier_requests r where exists(select 1 from supplier_request_lines t
                         left join contract_lines l on l.id=t.contract_line_id
                         where t.request_id=r.id and (t.project_id=:project or l.contract_id=:contract))
                         and (:proc=0 or r.procurement_id=:proc) and (:admin or not exists(select 1 from supplier_request_lines t
                         where t.request_id=r.id and not exists(select 1 from project_responsible_engineers e
                         where e.project_id=t.project_id
                         and e.app_user_id=:actor))) order by r.created_at desc,r.id desc
                        """)
                .param("project", Objects.requireNonNullElse(s.projectId(), 0L))
                .param("contract", Objects.requireNonNullElse(s.contractId(), 0L))
                .param("proc", Objects.requireNonNullElse(s.procurementId(), 0L)).param("admin", access.admin())
                .param("actor", users.require().id()).param("stale", OffsetDateTime.now().minusMinutes(15));
        return query.query(Entry.class).list();
    }

    public Download download(long id) {
        var h = draft(id).head();
        if (h.fileKey() == null || !storage.exists(h.fileKey())) {
            throw new IllegalArgumentException("Вложение недоступно");
        }
        return new Download(h.fileName(), storage.resource(h.fileKey()));
    }
}
