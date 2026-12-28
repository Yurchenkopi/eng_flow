package ru.yurch.engflow.mail;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
class MailSecretBox {

    private static final int NONCE_SIZE = 12;
    private static final String INVALID_KEY = "Для почты нужен ENGFLOW_MAIL_ENCRYPTION_KEY: 32 случайных байта в Base64.";
    private final Environment environment;
    private final SecureRandom random = new SecureRandom();

    MailSecretBox(Environment environment) {
        this.environment = environment;
    }

    private SecretKeySpec key() {
        String value;
        try {
            value = environment.getProperty("engflow.mail.encryption-key", environment.getProperty("ENGFLOW_MAIL_ENCRYPTION_KEY", ""));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(INVALID_KEY);
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException("Администратору нужно настроить ENGFLOW_MAIL_ENCRYPTION_KEY на сервере EngFlow.");
        }
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(INVALID_KEY);
        }
        try {
            if (raw.length != 32) {
                throw new IllegalArgumentException(INVALID_KEY);
            }
            return new SecretKeySpec(raw, "AES");
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    String keyProblem() {
        try {
            key();
            return null;
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        }
    }

    private Cipher cipher(int mode, long owner, byte[] nonce) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key(), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(("engflow:mail-account:v1:" + owner).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    String seal(long owner, String password) {
        byte[] nonce = new byte[NONCE_SIZE];
        random.nextBytes(nonce);
        byte[] value = password.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, owner, nonce).doFinal(value);
            byte[] combined = ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
            return "v1:" + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException ex) {
            throw new IllegalArgumentException("Не удалось защитить пароль приложения. Проверьте конфигурацию сервера.");
        } finally {
            Arrays.fill(value, (byte) 0);
        }
    }

    String open(long owner, String envelope) {
        String problem = keyProblem();
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        try {
            if (envelope == null || !envelope.startsWith("v1:")) {
                throw new IllegalArgumentException();
            }
            byte[] raw = Base64.getDecoder().decode(envelope.substring(3));
            if (raw.length <= NONCE_SIZE + 16) {
                throw new IllegalArgumentException();
            }
            byte[] nonce = Arrays.copyOf(raw, NONCE_SIZE);
            byte[] clear = cipher(Cipher.DECRYPT_MODE, owner, nonce).doFinal(raw, NONCE_SIZE, raw.length - NONCE_SIZE);
            try {
                return new String(clear, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(clear, (byte) 0);
            }
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalArgumentException("Не удалось открыть сохранённый пароль. Проверьте ключ сервера или задайте пароль заново.");
        }
    }
}
