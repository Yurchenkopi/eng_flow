package ru.yurch.engflow.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.access.AccessDeniedException;
import ru.yurch.engflow.model.UserRole;
import ru.yurch.engflow.security.CurrentUserService;

class SystemBackupSecurityTest {

    private final MaintenanceGate gate = new MaintenanceGate();

    private SystemBackupService backup(CurrentUserService.Actor cached, CurrentUserService.Actor fresh) {
        var users = new CurrentUserService(null) {

            @Override
            public Actor require() {
                return cached;
            }

            @Override
            public Actor byUsername(String username) {
                return fresh;
            }
        };
        // Deliberately no data source, storage path or key: authorization must precede
        // all access.
        return new SystemBackupService(new MockEnvironment(), new JdbcTemplate(), new DataSourceTransactionManager(), users, null, gate);
    }

    @Test
    void rejectsNonAdminEvenForListAndConfiguration() {
        var reader = new CurrentUserService.Actor(1, "reader", "Reader", 1, Set.of(), null);
        var backup = backup(reader, reader);
        assertThatThrownBy(backup::list).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(backup::configurationStatus).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> gate.exclusive(backup::create)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsUnserializedCallAndRechecksCachedAdminBeforeAccessingFilesOrDatabase() {
        var old = new CurrentUserService.Actor(1, "administrator", "Admin", 1, Set.of(UserRole.ADMIN), null);
        var backup = backup(old, null);
        assertThatThrownBy(backup::create).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> gate.exclusive(backup::create)).isInstanceOf(AccessDeniedException.class);
    }
}
