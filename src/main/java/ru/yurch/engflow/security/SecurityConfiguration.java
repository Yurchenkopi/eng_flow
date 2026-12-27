package ru.yurch.engflow.security;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.env.Environment;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.repository.AppUserRepository;

@Configuration
@EnableMethodSecurity
public class SecurityConfiguration {

    @Bean
    PasswordEncoder passwords() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    UserDetailsService userDetails(AppUserRepository users) {
        return username -> AppPrincipal.from(users.findByUsername(username.trim().toLowerCase(java.util.Locale.ROOT))
                .orElseThrow(() -> new UsernameNotFoundException("Неверное имя пользователя или пароль")));
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(
            type = org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
    SecurityFilterChain webSecurity(HttpSecurity http, CurrentUserService current, UserAdministrationService users) throws Exception {
        SavedRequestAwareAuthenticationSuccessHandler saved = new SavedRequestAwareAuthenticationSuccessHandler();
        http.authorizeHttpRequests(
                requests -> requests
                        .requestMatchers("/login", "/css/**", "/js/**", "/favicon.svg", "/favicon.ico", "/error", "/access-denied")
                        .permitAll()
                        .anyRequest().authenticated())
                .formLogin(login -> login.loginPage("/login").successHandler((request, response, authentication) -> {
                    users.loggedIn(authentication.getName());
                    saved.onAuthenticationSuccess(request, response, authentication);
                }).permitAll())
                .logout(logout -> logout.logoutSuccessUrl("/login?logout").invalidateHttpSession(true).deleteCookies("JSESSIONID"))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .exceptionHandling(errors -> errors.accessDeniedPage("/access-denied"))
                .addFilterAfter(new SessionRevisionFilter(current), SecurityContextHolderFilter.class);
        return http.build();
    }

    @Bean
    ApplicationRunner bootstrapAdmin(UserAdministrationService users, Environment environment) {
        return args -> {
            users.bootstrap(environment.getProperty("engflow.security.bootstrap.username"),
                    environment.getProperty("engflow.security.bootstrap.password"),
                    environment.getProperty("engflow.security.bootstrap.full-name"));
        };
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor writeAuthorization(ObjectProvider<AccessService> access) {
        var pointcut = new StaticMethodMatcherPointcut() {

            @Override
            public boolean matches(Method method, Class<?> targetClass) {
                if (!targetClass.getPackageName().equals("ru.yurch.engflow.service") || !Modifier.isPublic(method.getModifiers())) {
                    return false;
                }
                Transactional transaction = AnnotatedElementUtils.findMergedAnnotation(method, Transactional.class);
                if (transaction == null) {
                    transaction = AnnotatedElementUtils.findMergedAnnotation(targetClass, Transactional.class);
                }
                return transaction != null && !transaction.readOnly();
            }
        };
        return new AuthorizationManagerBeforeMethodInterceptor(pointcut,
                (authentication, invocation) -> new AuthorizationDecision(access.getObject().authorize(invocation)));
    }
}
