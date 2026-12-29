package ru.yurch.engflow.mail;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.security.CurrentUserService;

@Service
public class MailAccountService {

    public record Settings(long userId, String provider, String senderName, String email, String username, String smtpHost, int smtpPort,
            String smtpSecurity, String imapHost, int imapPort, String imapSecurity, boolean saveSent, String sentFolder) {
    }

    public static String senderToken(Settings settings) {
        try {
            var value = settings.userId() + "\n" + settings.email() + "\n" + settings.senderName();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    public record Credentials(Settings settings, String password) {

        @Override
        public String toString() {
            return "MailCredentials[redacted]";
        }
    }

    private record Row(Settings settings, String secret) {

        @Override
        public String toString() {
            return "MailAccountRow[redacted]";
        }
    }

    private final JdbcTemplate jdbc;
    private final CurrentUserService current;
    private final MailProfiles profiles;
    private final MailSecretBox secrets;

    MailAccountService(JdbcTemplate jdbc, CurrentUserService current, MailProfiles profiles, MailSecretBox secrets) {
        this.jdbc = jdbc;
        this.current = current;
        this.profiles = profiles;
        this.secrets = secrets;
    }

    private Settings settings(ResultSet rs) throws SQLException {
        return new Settings(rs.getLong("user_id"), rs.getString("provider"), rs.getString("sender_name"), rs.getString("email"),
                rs.getString("auth_username"), rs.getString("smtp_host"), rs.getInt("smtp_port"), rs.getString("smtp_security"),
                rs.getString("imap_host"), rs.getInt("imap_port"), rs.getString("imap_security"), rs.getBoolean("save_sent"),
                rs.getString("sent_folder"));
    }

    private Optional<Row> row(long owner) {
        return jdbc.query("select * from mail_accounts where user_id=?", (r, n) -> new Row(settings(r), r.getString("password_ciphertext")),
                owner).stream().findFirst();
    }

    public Optional<Settings> currentSettings() {
        return row(current.require().id()).map(Row::settings);
    }

    List<MailProfiles.Choice> choices() {
        return profiles.choices();
    }

    String keyProblem() {
        return secrets.keyProblem();
    }

    private boolean matches(Settings s, MailProfiles.Profile p) {
        return s.smtpHost().equalsIgnoreCase(p.smtpHost()) && s.smtpPort() == p.smtpPort()
                && s.smtpSecurity().equalsIgnoreCase(p.smtpSecurity())
                && s.imapHost().equalsIgnoreCase(p.imapHost()) && s.imapPort() == p.imapPort()
                && s.imapSecurity().equalsIgnoreCase(p.imapSecurity());
    }

    public Credentials currentCredentials() {
        long owner = current.require().id();
        var account = row(owner).orElseThrow(() -> new IllegalArgumentException("Почтовый аккаунт не настроен."));
        if (!matches(account.settings(), profiles.require(account.settings().provider()))) {
            throw new IllegalArgumentException(
                    "Параметры сервиса изменены администратором. Сохраните настройки с новым паролем приложения.");
        }
        return new Credentials(account.settings(), secrets.open(owner, account.secret()));
    }

    static String mailbox(String value) {
        String address = field(value, 254, true, "Укажите один корректный адрес электронной почты.");
        try {
            var parsed = new InternetAddress(address, true);
            parsed.validate();
            if (parsed.isGroup() || parsed.getPersonal() != null || !address.equals(parsed.getAddress()) || !address.contains("@")) {
                throw new AddressException();
            }
        } catch (AddressException ex) {
            throw new IllegalArgumentException("Укажите один корректный адрес электронной почты.");
        }
        return address;
    }

    private static String field(String raw, int limit, boolean required, String error) {
        String value = raw == null ? "" : raw.trim();
        if (value.length() > limit || required && value.isBlank() || raw != null && raw.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(error);
        }
        return value;
    }

    @Transactional
    public void save(
            String provider,
            String senderName,
            String email,
            String username,
            String password,
            boolean saveSent,
            String sentFolder) {
        long owner = current.require().id();
        MailProfiles.Profile p = profiles.require(provider);
        String sender = field(senderName, 150, true, "Укажите имя отправителя (до 150 символов).");
        String address = mailbox(email);
        String login = field(username, 254, false, "Проверьте имя пользователя.");
        if (login.isEmpty()) {
            login = address;
        }
        String folder = field(sentFolder, 255, false, "Проверьте название папки отправленных писем.");
        String keyError = secrets.keyProblem();
        if (keyError != null) {
            throw new IllegalArgumentException(keyError);
        }
        jdbc.queryForObject("select id from app_users where id=? for update", Long.class, owner);
        var existing = row(owner);
        boolean replace = password != null && !password.isEmpty();
        if (replace && (password.isBlank() || password.length() > 1024 || password.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("Проверьте пароль приложения.");
        }
        if (!replace && (existing.isEmpty() || !existing.get().settings().provider().equals(provider)
                || !matches(existing.get().settings(), p)
                || !existing.get().settings().email().equalsIgnoreCase(address) || !existing.get().settings().username().equals(login))) {
            throw new IllegalArgumentException("Введите пароль приложения для этого почтового аккаунта.");
        }
        String secret = replace ? secrets.seal(owner, password) : existing.orElseThrow().secret();
        String args = existing.isPresent() ? """
                update mail_accounts set provider=?,sender_name=?,email=?,auth_username=?,smtp_host=?,smtp_port=?,smtp_security=?,
                imap_host=?,imap_port=?,imap_security=?,save_sent=?,sent_folder=?,password_ciphertext=? where user_id=?
                """ : """
                insert into mail_accounts(provider,sender_name,email,auth_username,smtp_host,smtp_port,smtp_security,imap_host,imap_port,
                imap_security,save_sent,sent_folder,password_ciphertext,user_id) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """;
        jdbc.update(args, provider, sender, address, login, p.smtpHost(), p.smtpPort(), p.smtpSecurity().toUpperCase(Locale.ROOT),
                p.imapHost(), p.imapPort(), p.imapSecurity().toUpperCase(Locale.ROOT), saveSent, folder, secret, owner);
    }

    @Transactional
    public void disconnect() {
        long owner = current.require().id();
        jdbc.queryForObject("select id from app_users where id=? for update", Long.class, owner);
        jdbc.update("delete from mail_accounts where user_id=?", owner);
    }
}
