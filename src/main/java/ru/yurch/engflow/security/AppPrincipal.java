package ru.yurch.engflow.security;

import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import ru.yurch.engflow.model.AppUser;

public final class AppPrincipal implements UserDetails, CredentialsContainer, Serializable {

    private final String username;
    private transient String password;
    private final long version;
    private final boolean enabled;
    private final List<SimpleGrantedAuthority> authorities;

    private AppPrincipal(AppUser user) {
        username = user.getUsername();
        password = user.getPasswordHash();
        version = user.getSecurityVersion();
        enabled = user.isEnabled();
        authorities = user.getRoles().stream().map(role -> new SimpleGrantedAuthority("ROLE_" + role.name())).toList();
    }

    public static AppPrincipal from(AppUser user) {
        return new AppPrincipal(user);
    }

    public long version() {
        return version;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public String getPassword() {
        return password;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public void eraseCredentials() {
        password = null;
    }
}
