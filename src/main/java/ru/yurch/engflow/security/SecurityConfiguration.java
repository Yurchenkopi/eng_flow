package ru.yurch.engflow.security;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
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
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.repository.AppUserRepository;
import ru.yurch.engflow.service.MaintenanceGate;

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
    SecurityFilterChain webSecurity(
            HttpSecurity http,
            CurrentUserService current,
            UserAdministrationService users,
            MaintenanceGate gate) throws Exception {
        var cache = new HttpSessionRequestCache();
        cache.setRequestMatcher(request -> "GET".equals(request.getMethod()));
        SavedRequestAwareAuthenticationSuccessHandler saved = new SavedRequestAwareAuthenticationSuccessHandler();
        saved.setRequestCache(cache);
        http.authorizeHttpRequests(
                requests -> requests
                        .requestMatchers("/login", "/css/**", "/js/**", "/favicon.svg", "/favicon.ico", "/error", "/access-denied")
                        .permitAll()
                        .anyRequest().authenticated())
                .requestCache(requests -> requests.requestCache(cache))
                .formLogin(login -> login.loginPage("/login").successHandler((request, response, authentication) -> {
                    users.loggedIn(authentication.getName());
                    saved.onAuthenticationSuccess(request, response, authentication);
                }).permitAll())
                .logout(logout -> logout.logoutSuccessUrl("/login?logout").invalidateHttpSession(true).deleteCookies("JSESSIONID"))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .exceptionHandling(errors -> errors.accessDeniedPage("/access-denied"))
                .addFilterBefore(new MaintenanceRequestFilter(gate), SecurityContextHolderFilter.class)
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

    private static boolean unitMutation(Method method, Class<?> type) {
        return type.getName().equals("ru.yurch.engflow.service.MeasurementUnitService")
                && java.util.Set.of("save", "delete").contains(method.getName());
    }

    /**
     * The request filter covers HTTP uploads, document generation and SMTP. Hold a
     * permit around transaction lifetimes and explicit non-transactional I/O entry
     * points for direct service calls as well.
     */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor maintenanceAdmission(ObjectProvider<MaintenanceGate> gate) {
        var pointcut = new StaticMethodMatcherPointcut() {

            @Override
            public boolean matches(Method method, Class<?> targetClass) {
                if (!targetClass.getName().startsWith("ru.yurch.engflow.")
                        || !Modifier.isPublic(method.getModifiers()) || Modifier.isStatic(method.getModifiers())) {
                    return false;
                }
                String type = targetClass.getName();
                if (type.equals("ru.yurch.engflow.service.SystemMaintenanceService")
                        || type.equals("ru.yurch.engflow.service.SystemBackupService")) {
                    return false; // these entry points take the exclusive permit themselves
                }
                if (unitMutation(method, targetClass)) {
                    return true;
                }
                if (type.equals("ru.yurch.engflow.service.FileStorageService")
                        || type.equals("ru.yurch.engflow.service.InvoicePaymentMailService")
                        || type.equals("ru.yurch.engflow.service.RfqMailService")
                        || type.equals("ru.yurch.engflow.service.UniversalMailService")) {
                    return true;
                }
                Transactional tx = AnnotatedElementUtils.findMergedAnnotation(method, Transactional.class);
                return tx != null || AnnotatedElementUtils.findMergedAnnotation(targetClass, Transactional.class) != null;
            }
        };
        var advisor = new DefaultPointcutAdvisor(pointcut, (MethodInterceptor) invocation -> {
            MaintenanceGate admission = gate.getObject();
            Class<?> type = invocation.getThis().getClass();
            boolean exclusive = unitMutation(invocation.getMethod(), org.springframework.util.ClassUtils.getUserClass(type));
            try (MaintenanceGate.Permit permit = exclusive ? admission.enterExclusive() : admission.shared()) {
                return invocation.proceed();
            }
        });
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        return advisor;
    }

}
