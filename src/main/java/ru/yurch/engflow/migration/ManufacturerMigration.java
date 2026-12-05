package ru.yurch.engflow.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import liquibase.change.custom.CustomTaskChange;
import liquibase.database.Database;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.CustomChangeException;
import liquibase.exception.ValidationErrors;
import liquibase.resource.ResourceAccessor;

public class ManufacturerMigration implements CustomTaskChange {

    public static String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    @Override
    public void execute(Database database) throws CustomChangeException {
        try {
            migrate(((JdbcConnection) database.getConnection()).getUnderlyingConnection());
        } catch (Exception exception) {
            throw new CustomChangeException(exception);
        }
    }

    public static void migrate(Connection connection) throws Exception {
        List<Maker> organizations = new ArrayList<>();
        java.util.Set<Long> manufacturerRoles = new java.util.HashSet<>();
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("select organization_id from organization_roles where role='MANUFACTURER'")) {
            while (rows.next()) {
                manufacturerRoles.add(rows.getLong(1));
            }
        }
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("select id,name,short_name from organizations")) {
            while (rows.next()) {
                organizations.add(new Maker(rows.getLong(1), normalize(rows.getString(2)), normalize(rows.getString(3))));
            }
        }
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("select id,manufacturer from catalog_items where manufacturer_id is null")) {
            while (rows.next()) {
                String original = rows.getString(2);
                String normalized = normalize(original);
                if (normalized.isEmpty()) {
                    continue;
                }
                List<Maker> matches = organizations.stream()
                        .filter(m -> m.name().equals(normalized) || m.shortName().equals(normalized)).toList();
                if (matches.size() > 1) {
                    continue;
                }
                long id;
                if (matches.isEmpty()) {
                    try (PreparedStatement insert = connection.prepareStatement("insert into organizations(name) values (?)",
                            Statement.RETURN_GENERATED_KEYS)) {
                        insert.setString(1, original.trim().replaceAll("\\s+", " "));
                        insert.executeUpdate();
                        try (ResultSet keys = insert.getGeneratedKeys()) {
                            keys.next();
                            id = keys.getLong(1);
                        }
                    }
                    organizations.add(new Maker(id, normalized, ""));
                } else {
                    id = matches.getFirst().id();
                }
                if (manufacturerRoles.add(id)) {
                    try (PreparedStatement role = connection.prepareStatement(
                            "insert into organization_roles(organization_id,role) values (?, 'MANUFACTURER')")) {
                        role.setLong(1, id);
                        role.executeUpdate();
                    }
                }
                try (PreparedStatement update = connection.prepareStatement("update catalog_items set manufacturer_id=? where id=?")) {
                    update.setLong(1, id);
                    update.setLong(2, rows.getLong(1));
                    update.executeUpdate();
                }
            }
        }
    }

    private record Maker(long id, String name, String shortName) {
    }

    @Override
    public String getConfirmationMessage() {
        return "Производители перенесены, исходные значения сохранены";
    }

    @Override
    public void setUp() {
    }

    @Override
    public void setFileOpener(ResourceAccessor resourceAccessor) {
    }

    @Override
    public ValidationErrors validate(Database database) {
        return new ValidationErrors();
    }
}
