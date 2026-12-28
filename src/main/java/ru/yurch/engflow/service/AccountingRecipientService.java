package ru.yurch.engflow.service;

import java.util.List;
import java.util.Locale;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.yurch.engflow.security.AccessService;

@Service
public class AccountingRecipientService {

    public record Recipient(long id, String address, String note, boolean selectedByDefault) {
    }

    private final JdbcClient db;
    private final AccessService access;

    public AccountingRecipientService(JdbcClient db, AccessService access) {
        this.db = db;
        this.access = access;
    }

    public List<Recipient> all() {
        if (!access.createProject()) {
            throw new AccessDeniedException("Адреса бухгалтерии доступны при подготовке счетов");
        }
        return db.sql("select id,address,note,selected_by_default from accounting_recipients order by selected_by_default desc,id")
                .query((row, index) -> new Recipient(row.getLong(1), row.getString(2), row.getString(3), row.getBoolean(4))).list();
    }

    public void requireAdmin() {
        if (!access.admin()) {
            throw new AccessDeniedException("Общие адреса изменяет администратор");
        }
    }

    @Transactional
    public void save(Long id, String rawAddress, String rawNote, boolean selectedByDefault) {
        requireAdmin();
        String address = rawAddress == null ? "" : rawAddress.strip();
        String note = rawNote == null ? "" : rawNote.strip();
        if (address.length() > 254 || note.length() > 255 || note.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Проверьте длину адреса и пояснения");
        }
        try {
            var mailbox = new InternetAddress(address, true);
            mailbox.validate();
            if (mailbox.isGroup() || !address.equals(mailbox.getAddress()) || address.chars().anyMatch(Character::isISOControl)) {
                throw new AddressException();
            }
        } catch (AddressException ex) {
            throw new IllegalArgumentException("Укажите один адрес электронной почты без имени и комментариев");
        }
        String key = address.toLowerCase(Locale.ROOT);
        try {
            if (id == null) {
                db.sql("insert into accounting_recipients(address,address_key,note,selected_by_default) values(?,?,?,?)")
                        .params(address, key, note, selectedByDefault).update();
            } else if (db.sql("update accounting_recipients set address=?,address_key=?,note=?,selected_by_default=? where id=?")
                    .params(address, key, note, selectedByDefault, id).update() != 1) {
                throw new IllegalArgumentException("Адрес не найден. Обновите список");
            }
        } catch (DuplicateKeyException ex) {
            throw new IllegalArgumentException("Этот адрес уже есть в списке");
        }
    }

    @Transactional
    public void delete(long id) {
        requireAdmin();
        if (db.sql("delete from accounting_recipients where id=?").param(id).update() != 1) {
            throw new IllegalArgumentException("Адрес уже удалён");
        }
    }
}
