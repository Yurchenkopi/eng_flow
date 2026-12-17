package ru.yurch.engflow.security;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.model.AppUser;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.repository.AppUserRepository;

@Service
@Transactional(readOnly = true)
public class UserAdministrationService {

    private final AppUserRepository users;
    private final PasswordEncoder passwords;
    private final JdbcTemplate jdbc;
    private final CurrentUserService current;

    public UserAdministrationService(AppUserRepository users, PasswordEncoder passwords, JdbcTemplate jdbc, CurrentUserService current) {
        this.users = users;
        this.passwords = passwords;
        this.jdbc = jdbc;
        this.current = current;
    }

    public List<AppUser> list(String query) {
        admin();
        String text = query == null ? "" : query.toLowerCase(Locale.ROOT);
        return users.findAll().stream()
                .filter(u -> u.getUsername().contains(text) || u.getFullName().toLowerCase(Locale.ROOT).contains(text))
                .sorted(java.util.Comparator.comparing(AppUser::getUsername)).toList();
    }

    public UserForm form(long id) {
        admin();
        AppUser user = find(id);
        UserForm form = new UserForm();
        form.setUsername(user.getUsername());
        form.setFullName(user.getFullName());
        form.setEmail(user.getEmail());
        form.setEnabled(user.isEnabled());
        form.setRoles(new java.util.HashSet<>(user.getRoles()));
        return form;
    }

    public List<AppUser> engineers() {
        return users.findAll().stream().filter(u -> u.isEnabled() && u.getRoles().contains(UserRole.LEAD_ENGINEER)).toList();
    }

    @Transactional
    public AppUser save(Long id, UserForm form) {
        admin();
        lock();
        AppUser user = id == null ? new AppUser() : find(id);
        String username = form.getUsername().trim().toLowerCase(Locale.ROOT);
        var duplicate = users.findByUsername(username);
        if (duplicate.isPresent() && !duplicate.get().getId().equals(id)) {
            throw new IllegalArgumentException("Имя пользователя уже занято");
        }
        if (form.getRoles() == null || form.getRoles().isEmpty()) {
            throw new IllegalArgumentException("Укажите хотя бы одну роль");
        }
        boolean retainsAdmin = form.isEnabled() && form.getRoles().contains(UserRole.ADMIN);
        if (id != null && user.isEnabled() && user.getRoles().contains(UserRole.ADMIN) && !retainsAdmin && activeAdmins() <= 1) {
            throw new IllegalArgumentException("Должен оставаться хотя бы один активный администратор");
        }
        if (id == null || (form.getPassword() != null && !form.getPassword().isEmpty())) {
            validatePassword(form.getPassword());
            user.setPasswordHash(passwords.encode(form.getPassword()));
        }
        user.setUsername(username);
        user.setFullName(form.getFullName().trim());
        user.setEmail(form.getEmail() == null || form.getEmail().isBlank() ? null : form.getEmail().trim());
        user.setEnabled(form.isEnabled());
        user.setRoles(new java.util.HashSet<>(form.getRoles()));
        user.setSecurityVersion(user.getSecurityVersion() + 1);
        return users.saveAndFlush(user);
    }

    @Transactional
    public void changePassword(String oldPassword, String newPassword, String confirmation) {
        lock();
        AppUser user = find(current.require().id());
        if (!passwords.matches(oldPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("Текущий пароль неверен");
        }
        if (!java.util.Objects.equals(newPassword, confirmation)) {
            throw new IllegalArgumentException("Пароли не совпадают");
        }
        validatePassword(newPassword);
        user.setPasswordHash(passwords.encode(newPassword));
        user.setSecurityVersion(user.getSecurityVersion() + 1);
    }

    @Transactional
    public void bootstrap(String username, String password, String fullName) {
        lock();
        if (activeAdmins() > 0) {
            return;
        }
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new IllegalStateException("Нет активного администратора. Задайте ENGFLOW_ADMIN_USERNAME и ENGFLOW_ADMIN_PASSWORD");
        }
        String normalized = username.trim().toLowerCase(Locale.ROOT);
        if (users.findByUsername(normalized).isPresent()) {
            throw new IllegalStateException("Имя первоначального администратора уже существует. Выберите новое имя");
        }
        if (!normalized.matches("[a-z0-9._-]{3,100}")) {
            throw new IllegalStateException("Недопустимое имя администратора");
        }
        validatePassword(password);
        AppUser user = new AppUser();
        user.setUsername(normalized);
        user.setFullName(fullName == null || fullName.isBlank() ? normalized : fullName);
        user.setPasswordHash(passwords.encode(password));
        user.getRoles().add(UserRole.ADMIN);
        users.saveAndFlush(user);
    }

    @Transactional
    public void loggedIn(String username) {
        jdbc.update("update app_users set last_login_at=? where username=?", java.sql.Timestamp.from(Instant.now()), username);
    }

    private AppUser find(long id) {
        return users.findById(id).orElseThrow(() -> new IllegalArgumentException("Пользователь не найден"));
    }

    private long activeAdmins() {
        return jdbc.queryForObject("select count(*) from app_users u join app_user_roles r on r.app_user_id=u.id "
                + "where u.enabled=true and r.role='ADMIN'", Long.class);
    }

    private void lock() {
        jdbc.queryForList("select id from security_settings where id=1 for update");
    }

    private void admin() {
        if (!current.require().has(UserRole.ADMIN)) {
            throw new AccessDeniedException("Требуются права администратора");
        }
    }

    private void validatePassword(String password) {
        if (password == null || password.length() < 12 || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Пароль должен содержать минимум 12 символов и не более 72 байт UTF-8");
        }
    }
}
