package ru.yurch.engflow.mail;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Properties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Allow-listed nonsecret recovery settings; never export the mail encryption
 * key itself.
 */
@Component
public class MailRecoverySettings {

    private final Environment environment;
    private final MailProfiles profiles;

    MailRecoverySettings(Environment environment, MailProfiles profiles) {
        this.environment = environment;
        this.profiles = profiles;
    }

    public Properties snapshot(boolean encryptedAccountsExist) {
        var result = new Properties();
        String key = environment.getProperty("engflow.mail.encryption-key", environment.getProperty("ENGFLOW_MAIL_ENCRYPTION_KEY", ""));
        if (key.isBlank() && encryptedAccountsExist) {
            throw new IllegalStateException("Почтовые аккаунты зашифрованы, но ключ сервера не указан.");
        }
        result.setProperty("mail.key.sha256", key.isBlank() ? "not-configured" : fingerprint(key));
        for (var entry : profiles.choices()) {
            if (!entry.id().equals("yandex")) {
                String prefix = "engflow.mail.profiles." + entry.id() + ".";
                var p = entry.profile();
                result.setProperty(prefix + "title", p.title());
                result.setProperty(prefix + "smtp-host", p.smtpHost());
                result.setProperty(prefix + "smtp-port", Integer.toString(p.smtpPort()));
                result.setProperty(prefix + "smtp-security", p.smtpSecurity());
                result.setProperty(prefix + "imap-host", p.imapHost());
                result.setProperty(prefix + "imap-port", Integer.toString(p.imapPort()));
                result.setProperty(prefix + "imap-security", p.imapSecurity());
            }
        }
        return result;
    }

    private static String fingerprint(String key) {
        byte[] raw = null;
        try {
            raw = Base64.getDecoder().decode(key.strip());
            if (raw.length != 32) {
                throw new IllegalArgumentException();
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));
        } catch (IllegalArgumentException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Проверьте конфигурацию ключа почты перед резервным копированием.");
        } finally {
            if (raw != null) {
                Arrays.fill(raw, (byte) 0);
            }
        }
    }
}
