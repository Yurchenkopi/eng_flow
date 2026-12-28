package ru.yurch.engflow.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class MaintenanceCatalogTest {

    @Test
    void catalogCoversAllCreatesAndDoesNotOverlapPreservedTables() throws Exception {
        Set<String> actual = new HashSet<>(Set.of("databasechangelog", "databasechangeloglock"));
        var create = Pattern.compile("(?:createTable:\\s+tableName:\\s*|CREATE TABLE\\s+)(\\w+)");
        try (var migrations = Files.list(Path.of("src/main/resources/db/changelog/changes"))) {
            for (var file : migrations.filter(p -> p.toString().endsWith(".yaml")).toList()) {
                var match = create.matcher(Files.readString(file));
                while (match.find()) {
                    actual.add(match.group(1));
                }
            }
        }
        Set<String> classified = new HashSet<>(MaintenanceCatalog.PRESERVE);
        for (var table : MaintenanceCatalog.WORK) {
            assertThat(classified.add(table.name())).as(table.name()).isTrue();
        }
        assertThat(classified).containsExactlyInAnyOrderElementsOf(actual);
    }
}
