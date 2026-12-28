package ru.yurch.engflow.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.MeasurementUnit;
import ru.yurch.engflow.repository.MeasurementUnitRepository;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.security.CurrentUserService;

@Service
@Transactional(readOnly = true)
public class MeasurementUnitService {

    private final MeasurementUnitRepository repository;
    private final MeasurementUnitUsage usage;
    private final CurrentUserService users;

    public MeasurementUnitService(MeasurementUnitRepository repository, MeasurementUnitUsage usage, CurrentUserService users) {
        this.repository = repository;
        this.usage = usage;
        this.users = users;
    }

    public List<MeasurementUnit> findAll() {
        return repository.findAllByOrderByIdAsc();
    }

    public List<MeasurementUnit> findSelectable(Long currentId) {
        return findAll().stream().filter(unit -> unit.isActive() || Objects.equals(currentId, unit.getId())).toList();
    }

    public MeasurementUnit findById(Long id) {
        return repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Единица измерения не найдена: " + id));
    }

    public MeasurementUnit selectable(Long id, MeasurementUnit current) {
        var selected = findById(id);
        if (!selected.isActive() && (current == null || !Objects.equals(current.getId(), id))) {
            throw new IllegalArgumentException("Неактивная единица недоступна для нового назначения");
        }
        return selected;
    }

    void checkItemChange(long itemId, MeasurementUnit before, MeasurementUnit after) {
        if (!Objects.equals(before.getId(), after.getId())) {
            usage.requireCompatible(before.getId(), itemId, after.getQuantityStep());
        }
    }

    @Transactional
    public MeasurementUnit save(Long id, String name, String fullName, BigDecimal quantityStep, boolean active) {
        requireAdmin();
        String shortName = clean(name, 30, "Укажите обозначение длиной до 30 символов");
        String label = clean(fullName, 120, "Укажите наименование длиной до 120 символов");
        BigDecimal step = quantityStep == null ? null : quantityStep.stripTrailingZeros();
        if (step == null || step.signum() <= 0 || step.scale() > 4 || (long) step.precision() - step.scale() > 15) {
            throw new IllegalArgumentException("Шаг должен быть положительным числом: до 15 целых и 4 дробных знаков");
        }
        var unit = id == null ? new MeasurementUnit() : findById(id);
        if (piece(unit.getName()) && !piece(shortName)) {
            throw new IllegalArgumentException("Штучную единицу нельзя переименовать в другую единицу");
        }
        if (piece(shortName) && BigDecimal.ONE.compareTo(step) != 0) {
            throw new IllegalArgumentException("Для штучной единицы шаг должен быть равен 1");
        }
        if (findAll().stream().anyMatch(other -> !Objects.equals(id, other.getId()) && key(other.getName()).equals(key(shortName)))) {
            throw new IllegalArgumentException("Единица с таким обозначением уже существует");
        }
        if (id != null && unit.getQuantityStep().compareTo(step) != 0) {
            usage.requireCompatible(id, 0, step);
        }
        unit.setName(shortName);
        unit.setFullName(label);
        unit.setQuantityStep(step);
        unit.setActive(active);
        return repository.saveAndFlush(unit);
    }

    @Transactional
    public void delete(Long id) {
        requireAdmin();
        var unit = findById(id);
        if (usage.used(id, unit.getName())) {
            throw new IllegalArgumentException("Единица используется. Вместо удаления её можно сделать неактивной");
        }
        repository.delete(unit);
        repository.flush();
    }

    private void requireAdmin() {
        var session = users.require();
        var actor = users.byUsername(session.username());
        if (actor == null || actor.id() != session.id() || actor.version() != session.version() || !actor.has(UserRole.ADMIN)) {
            throw new AccessDeniedException("Настройка единиц измерения доступна администратору");
        }
    }

    private static String key(String value) {
        return value.replaceAll("(?U)\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    private static String clean(String value, int limit, String message) {
        String result = value == null ? "" : value.replaceAll("(?U)\\s+", " ").strip();
        if (result.isEmpty() || result.length() > limit) {
            throw new IllegalArgumentException(message);
        }
        return result;
    }

    private static boolean piece(String value) {
        return value != null && ("шт".equals(key(value)) || "шт.".equals(key(value)));
    }
}
