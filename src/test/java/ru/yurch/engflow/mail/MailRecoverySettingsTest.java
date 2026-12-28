package ru.yurch.engflow.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class MailRecoverySettingsTest {

    @Test
    void exportsOnlyKeyFingerprintAndAllowListedTransportProperties() throws Exception {
        var env = new MockEnvironment();
        var key = new byte[32];
        java.util.Arrays.fill(key, (byte) 7);
        String encoded = Base64.getEncoder().encodeToString(key);
        env.setProperty("engflow.mail.encryption-key", encoded);
        env.setProperty("spring.datasource.password", "not-for-export");
        env.setProperty("engflow.mail.profiles.local.title", "Local server");
        env.setProperty("engflow.mail.profiles.local.smtp-host", "smtp.test");
        env.setProperty("engflow.mail.profiles.local.smtp-port", "465");
        env.setProperty("engflow.mail.profiles.local.smtp-security", "TLS");
        env.setProperty("engflow.mail.profiles.local.imap-host", "imap.test");
        env.setProperty("engflow.mail.profiles.local.imap-port", "993");
        env.setProperty("engflow.mail.profiles.local.imap-security", "TLS");
        var config = new MailRecoverySettings(env, new MailProfiles(env)).snapshot(true);
        String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key));
        assertThat(config.getProperty("mail.key.sha256")).isEqualTo(fingerprint);
        assertThat(config.getProperty("engflow.mail.profiles.local.smtp-host")).isEqualTo("smtp.test");
        assertThat(config.toString()).doesNotContain(encoded, "not-for-export");
    }

    @Test
    void encryptedAccountsCannotBeBackedUpWithMissingOrCorruptKey() {
        var env = new MockEnvironment();
        var settings = new MailRecoverySettings(env, new MailProfiles(env));
        assertThat(settings.snapshot(false).getProperty("mail.key.sha256")).isEqualTo("not-configured");
        assertThatThrownBy(() -> settings.snapshot(true)).isInstanceOf(IllegalStateException.class);
        env.setProperty("engflow.mail.encryption-key", "deliberately-invalid");
        assertThatThrownBy(() -> settings.snapshot(true)).hasMessageNotContaining("deliberately-invalid");
    }
}
