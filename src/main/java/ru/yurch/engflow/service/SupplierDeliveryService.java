package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.Procurement;
import ru.yurch.engflow.model.ProcurementLine;
import ru.yurch.engflow.model.SupplierDelivery;
import ru.yurch.engflow.model.SupplierDeliveryLine;
import ru.yurch.engflow.repository.ProcurementLineRepository;
import ru.yurch.engflow.repository.ProcurementRepository;
import ru.yurch.engflow.repository.SupplierDeliveryLineRepository;
import ru.yurch.engflow.repository.SupplierDeliveryRepository;
import ru.yurch.engflow.repository.SupplierInvoiceLineRepository;

@Service
@Transactional(readOnly = true)
public class SupplierDeliveryService {

    private final ru.yurch.engflow.security.CurrentUserService currentUser;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final SupplierDeliveryRepository deliveries;
    private final SupplierDeliveryLineRepository deliveryLines;
    private final ProcurementRepository procurements;
    private final ProcurementLineRepository procurementLines;
    private final SupplierInvoiceLineRepository invoiceLines;

    public SupplierDeliveryService(
            ru.yurch.engflow.security.CurrentUserService currentUser,
            org.springframework.jdbc.core.JdbcTemplate jdbc,
            SupplierDeliveryRepository deliveries,
            SupplierDeliveryLineRepository deliveryLines,
            ProcurementRepository procurements,
            ProcurementLineRepository procurementLines,
            SupplierInvoiceLineRepository invoiceLines) {
        this.currentUser = currentUser;
        this.jdbc = jdbc;
        this.deliveries = deliveries;
        this.deliveryLines = deliveryLines;
        this.procurements = procurements;
        this.procurementLines = procurementLines;
        this.invoiceLines = invoiceLines;
    }

    public List<SupplierDelivery> findByProcurement(Long projectId, Long procurementId) {
        findProcurement(projectId, procurementId);
        return deliveries.findByProcurementIdOrderByReceivedDateDescIdDesc(procurementId);
    }

    public SupplierDelivery find(Long projectId, Long procurementId, Long id) {
        findProcurement(projectId, procurementId);
        return deliveries.findByIdAndProcurementId(id, procurementId).orElseThrow(() -> new IllegalArgumentException("Приход не найден"));
    }

    public SupplierDelivery prepare(Long projectId, Long procurementId) {
        SupplierDelivery delivery = new SupplierDelivery();
        delivery.setReceivedDate(LocalDate.now());
        delivery.setProcurement(findProcurement(projectId, procurementId));
        procurementLines.findByProcurementIdOrderByIdAsc(procurementId).forEach(line -> delivery.getLines().add(blankLine(line)));
        return delivery;
    }

    public SupplierDelivery prepareForEdit(Long projectId, Long procurementId, Long id) {
        SupplierDelivery current = find(projectId, procurementId, id);
        SupplierDelivery input = new SupplierDelivery();
        input.setId(current.getId());
        input.setProcurement(current.getProcurement());
        input.setReceivedDate(current.getReceivedDate());
        input.setNotes(current.getNotes());
        for (ProcurementLine procurementLine : procurementLines.findByProcurementIdOrderByIdAsc(procurementId)) {
            SupplierDeliveryLine formLine = blankLine(procurementLine);
            current.getLines().stream().filter(line -> line.getProcurementLine().getId().equals(procurementLine.getId())).findFirst()
                    .ifPresent(existing -> {
                        formLine.setId(existing.getId());
                        formLine.setQuantity(existing.getQuantity());
                    });
            input.getLines().add(formLine);
        }
        return input;
    }

    public ProcurementLineProgress progress(ProcurementLine line) {
        BigDecimal ordered = ordered(line.getId());
        BigDecimal received = received(line.getId());
        return new ProcurementLineProgress(ordered, received, ordered.subtract(received).max(BigDecimal.ZERO));
    }

    @Transactional
    public SupplierDelivery create(Long projectId, Long procurementId, SupplierDelivery input) {
        return save(projectId, procurementId, null, input);
    }

    @Transactional
    public SupplierDelivery update(Long projectId, Long procurementId, Long id, SupplierDelivery input) {
        return save(projectId, procurementId, find(projectId, procurementId, id), input);
    }

    @Transactional
    public void delete(Long projectId, Long procurementId, Long id) {
        jdbc.queryForList("select id from procurements where id=? order by id for update", procurementId);
        deliveries.delete(find(projectId, procurementId, id));
    }

    private SupplierDelivery save(Long projectId, Long procurementId, SupplierDelivery current, SupplierDelivery input) {
        jdbc.queryForList("select id from procurements where id=? order by id for update", procurementId);
        Procurement procurement = findProcurement(projectId, procurementId);
        if (input.getReceivedDate() == null) {
            throw new IllegalArgumentException("Укажите дату прихода");
        }
        List<SupplierDeliveryLine> validLines = validLines(procurementId, current == null ? null : current.getId(), input.getLines());
        if (validLines.isEmpty()) {
            throw new IllegalArgumentException("Укажите полученное количество хотя бы по одной позиции");
        }
        SupplierDelivery target = current == null ? new SupplierDelivery() : current;
        var actor = currentUser.require();
        if (current == null) {
            target.setCreatedById(actor.id());
            target.setCreatedByName(actor.fullName());
        } else {
            target.setEditedById(actor.id());
            target.setEditedByName(actor.fullName());
            target.setEditedAt(java.time.Instant.now());
        }
        target.setProcurement(procurement);
        target.setReceivedDate(input.getReceivedDate());
        target.setNotes(trim(input.getNotes()));
        Map<Long, SupplierDeliveryLine> existing = new LinkedHashMap<>();
        target.getLines().forEach(line -> existing.put(line.getProcurementLine().getId(), line));
        Set<Long> retained = new HashSet<>();
        List<SupplierDeliveryLine> additions = new ArrayList<>();
        validLines.forEach(candidate -> {
            Long procurementLineId = candidate.getProcurementLine().getId();
            SupplierDeliveryLine line = existing.getOrDefault(procurementLineId, candidate);
            line.setProcurementLine(candidate.getProcurementLine());
            line.setQuantity(candidate.getQuantity());
            line.setDelivery(target);
            retained.add(procurementLineId);
            if (line.getId() == null) {
                additions.add(line);
            }
        });
        target.getLines().removeIf(line -> !retained.contains(line.getProcurementLine().getId()));
        target.getLines().addAll(additions);
        return deliveries.save(target);
    }

    private List<SupplierDeliveryLine> validLines(Long procurementId, Long currentDeliveryId, List<SupplierDeliveryLine> inputLines) {
        List<SupplierDeliveryLine> result = new ArrayList<>();
        Set<Long> selected = new HashSet<>();
        if (inputLines == null) {
            return result;
        }
        for (SupplierDeliveryLine input : inputLines) {
            if (input.getQuantity() == null || input.getQuantity().signum() == 0) {
                continue;
            }
            if (input.getQuantity().signum() < 0) {
                throw new IllegalArgumentException("Полученное количество не может быть отрицательным");
            }
            if (input.getProcurementLine() == null || input.getProcurementLine().getId() == null) {
                throw new IllegalArgumentException("Не указана позиция закупки");
            }
            ProcurementLine procurementLine = procurementLines.findByIdAndProcurementId(input.getProcurementLine().getId(), procurementId)
                    .orElseThrow(() -> new IllegalArgumentException("Позиция не принадлежит этой закупке"));
            if (!selected.add(procurementLine.getId())) {
                throw new IllegalArgumentException("Позиция может присутствовать в приходе только один раз");
            }
            validateQuantity(input.getQuantity(), procurementLine, currentDeliveryId);
            SupplierDeliveryLine line = new SupplierDeliveryLine();
            line.setProcurementLine(procurementLine);
            line.setQuantity(input.getQuantity());
            result.add(line);
        }
        return result;
    }

    private void validateQuantity(BigDecimal quantity, ProcurementLine procurementLine, Long currentDeliveryId) {
        BigDecimal ordered = ordered(procurementLine.getId());
        if (ordered.signum() == 0) {
            throw new IllegalArgumentException("Нельзя зарегистрировать приход: позиция еще не заказана");
        }
        BigDecimal alreadyReceived = currentDeliveryId == null
                ? received(procurementLine.getId())
                : deliveryLines.receivedByProcurementLineExcludingDelivery(procurementLine.getId(), currentDeliveryId);
        BigDecimal maximum = ordered.subtract(alreadyReceived).max(BigDecimal.ZERO);
        if (quantity.compareTo(maximum) > 0) {
            throw new IllegalArgumentException(
                    "Полученное количество превышает доступный остаток: " + maximum.stripTrailingZeros().toPlainString());
        }
        if (quantity.remainder(procurementLine.getProjectItem().getCatalogItem().getQuantityStep()).signum() != 0) {
            throw new IllegalArgumentException("Количество должно соответствовать шагу единицы измерения");
        }
    }

    private SupplierDeliveryLine blankLine(ProcurementLine line) {
        SupplierDeliveryLine result = new SupplierDeliveryLine();
        result.setProcurementLine(line);
        result.setQuantity(BigDecimal.ZERO);
        return result;
    }

    private Procurement findProcurement(Long projectId, Long procurementId) {
        return procurements.findActiveByIdAndProjectId(procurementId, projectId)
                .orElseThrow(() -> new IllegalArgumentException("Закупка не найдена"));
    }

    private BigDecimal ordered(Long procurementLineId) {
        return invoiceLines.orderedByProcurementLine(procurementLineId);
    }

    private BigDecimal received(Long procurementLineId) {
        return deliveryLines.receivedByProcurementLine(procurementLineId);
    }

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
