package ru.yurch.engflow.security;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.HashSet;
import java.util.Set;
import ru.yurch.engflow.model.UserRole;

public class UserForm {

    @NotBlank
    @Pattern(regexp = "[a-zA-Z0-9._-]{3,100}", message = "Имя пользователя: 3–100 латинских букв, цифр, точек, дефисов или подчёркиваний")
    private String username;
    @NotBlank
    @Size(max = 255)
    private String fullName;
    @Email
    @Size(max = 255)
    private String email;
    private boolean enabled = true;
    private Set<UserRole> roles = new HashSet<>();
    private String password;

    public String getUsername() {
        return username;
    }

    public void setUsername(String value) {
        username = value;
    }

    public String getFullName() {
        return fullName;
    }

    public void setFullName(String value) {
        fullName = value;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String value) {
        email = value;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean value) {
        enabled = value;
    }

    public Set<UserRole> getRoles() {
        return roles;
    }

    public void setRoles(Set<UserRole> value) {
        roles = value;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String value) {
        password = value;
    }
}
