package ru.yurch.engflow.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.util.HttpSessionMutexListener;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class SecurityWebConfiguration implements WebMvcConfigurer {

    private final AccessService access;

    public SecurityWebConfiguration(AccessService access) {
        this.access = access;
    }

    @Bean
    HttpSessionMutexListener sessionMutexListener() {
        return new HttpSessionMutexListener();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {

            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (request.getRequestURI().equals(request.getContextPath() + "/access-denied")) {
                    return true;
                }
                String path = request.getRequestURI().substring(request.getContextPath().length());
                if ((path.equals("/system-settings") || path.startsWith("/system-settings/")) && !access.admin()) {
                    throw new AccessDeniedException("Настройки системы доступны только администратору");
                }
                if (java.util.Set.of("GET", "HEAD").contains(request.getMethod())
                        && (path.matches(".+/(new|edit|copy|analog-replacement|from-configuration)/?") || path.startsWith("/directories/"))
                        && !access.canOpenForm(path.replaceFirst("/$", ""))) {
                    throw new AccessDeniedException("Форма изменения недоступна");
                }
                if (!java.util.Set.of("GET", "HEAD", "OPTIONS").contains(request.getMethod())
                        && !access.canPost(request.getRequestURI().substring(request.getContextPath().length()))) {
                    throw new AccessDeniedException("Изменение данных запрещено");
                }
                return true;
            }
        });
    }
}
