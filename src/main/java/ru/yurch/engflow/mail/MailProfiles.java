package ru.yurch.engflow.mail;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
class MailProfiles {

    record Profile(String title, String smtpHost, int smtpPort, String smtpSecurity, String imapHost, int imapPort, String imapSecurity) {
    }

    record Choice(String id, Profile profile) {
    }

    static final Profile YANDEX = new Profile("Яндекс Почта", "smtp.yandex.ru", 465, "TLS", "imap.yandex.ru", 993, "TLS");
    private final Environment environment;

    MailProfiles(Environment environment) {
        this.environment = environment;
    }

    private Map<String, Profile> custom() {
        Map<String, Profile> result = new TreeMap<>();
        try {
            Map<String, Profile> configured = Binder.get(environment)
                    .bind("engflow.mail.profiles", Bindable.mapOf(String.class, Profile.class)).orElse(Map.of());
            configured.forEach((id, p) -> {
                if (id.matches("[a-z][a-z0-9-]{0,39}") && !"yandex".equals(id) && p.title() != null && !p.title().isBlank()
                        && endpoint(p.smtpHost(), p.smtpPort(), p.smtpSecurity())
                        && endpoint(p.imapHost(), p.imapPort(), p.imapSecurity())) {
                    result.put(id, p);
                }
            });
        } catch (org.springframework.boot.context.properties.bind.BindException ex) {
            // Broken optional transport configuration cannot weaken the built-in profile or
            // prevent startup.
        }
        return result;
    }

    List<Choice> choices() {
        List<Choice> result = new ArrayList<>();
        result.add(new Choice("yandex", YANDEX));
        custom().forEach((id, profile) -> result.add(new Choice(id, profile)));
        return List.copyOf(result);
    }

    Profile require(String id) {
        Profile profile = "yandex".equals(id) ? YANDEX : custom().get(id == null ? "" : id);
        if (profile == null) {
            throw new IllegalArgumentException("Почтовый сервис не разрешён настройками администратора.");
        }
        return profile;
    }

    private boolean endpoint(String host, int port, String security) {
        return host != null && host.length() <= 253 && host.matches("[a-zA-Z0-9][a-zA-Z0-9.-]*") && port > 0 && port <= 65535
                && security != null && List.of("TLS", "STARTTLS").contains(security.toUpperCase(Locale.ROOT));
    }
}
