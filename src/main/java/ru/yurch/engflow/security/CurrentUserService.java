package ru.yurch.engflow.security;

import java.util.Set;
import java.util.HashSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import ru.yurch.engflow.model.UserRole;

@Service
public class CurrentUserService {

    public record Actor(long id, String username, String fullName, long version, Set<UserRole> roles) {

        public boolean has(UserRole role) {
            return roles.contains(role);
        }
    }

    private final JdbcTemplate jdbc;

    public CurrentUserService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Actor find() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || authentication instanceof AnonymousAuthenticationToken) {
            return null;
        }
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet) {
            String key = CurrentUserService.class.getName() + "." + authentication.getName();
            Object existing = servlet.getRequest().getAttribute(key);
            if (existing instanceof Actor actor) {
                return actor;
            }
            if (Boolean.FALSE.equals(existing)) {
                return null;
            }
            Actor actor = byUsername(authentication.getName());
            servlet.getRequest().setAttribute(key, actor == null ? Boolean.FALSE : actor);
            return actor;
        }
        return byUsername(authentication.getName());
    }

    public Actor require() {
        Actor actor = find();
        if (actor == null) {
            throw new AccessDeniedException("Требуется активная учётная запись");
        }
        return actor;
    }

    public Actor byUsername(String username) {
        var rows = jdbc.queryForList("select id,username,full_name,security_version from app_users where username=? and enabled=true",
                username);
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        long id = ((Number) row.get("id")).longValue();
        Set<UserRole> roles = new HashSet<>();
        jdbc.queryForList("select role from app_user_roles where app_user_id=?", String.class, id)
                .forEach(role -> roles.add(UserRole.valueOf(role)));
        return new Actor(id, row.get("username").toString(), row.get("full_name").toString(),
                ((Number) row.get("security_version")).longValue(), Set.copyOf(roles));
    }
}
