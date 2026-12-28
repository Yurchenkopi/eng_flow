package ru.yurch.engflow.service;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class BackupPostgres {

    record Target(String host, int port, String database) {
    }

    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,62}");
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';

    private BackupPostgres() {
    }

    static Target target(String url) {
        try {
            if (url == null || !url.startsWith("jdbc:postgresql://")) {
                throw new URISyntaxException("", "");
            }
            URI uri = new URI(url.substring(5));
            String host = uri.getHost();
            String path = uri.getRawPath();
            int port = uri.getPort() == -1 ? 5432 : uri.getPort();
            if (host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || path == null || !path.startsWith("/") || !NAME.matcher(path.substring(1)).matches()
                    || port < 1 || port > 65535 || uri.getRawAuthority().endsWith(":") || host.contains("%")) {
                throw new URISyntaxException("", "");
            }
            if (host.startsWith("[")) {
                host = host.substring(1, host.length() - 1);
            }
            return new Target(host, port, path.substring(1));
        } catch (URISyntaxException ex) {
            throw new BackupProblem("Нужен обычный JDBC URL PostgreSQL с одним сервером, без дополнительных параметров.");
        }
    }

    static Path tool(String bin, String name) {
        String exe = WINDOWS ? name + ".exe" : name;
        if (bin != null && !bin.isBlank()) {
            Path dir = Path.of(bin);
            if (dir.isAbsolute() && Files.isRegularFile(dir.resolve(exe)) && Files.isExecutable(dir.resolve(exe))) {
                return dir.resolve(exe);
            }
        } else {
            for (String item : System.getenv().getOrDefault("PATH", "").split(Pattern.quote(java.io.File.pathSeparator))) {
                if (!item.isBlank()) {
                    Path dir = Path.of(item.replace("\"", ""));
                    if (dir.isAbsolute() && Files.isRegularFile(dir.resolve(exe)) && Files.isExecutable(dir.resolve(exe))) {
                        return dir.resolve(exe);
                    }
                }
            }
        }
        throw new BackupProblem("Не найдена утилита " + name + ". Укажите ENGFLOW_POSTGRES_BIN.");
    }

    static void dump(Path dump, String bin, Target db, String username, String password) throws IOException {
        if (username == null || username.isBlank() || username.chars().anyMatch(Character::isISOControl)) {
            throw new BackupProblem("Не настроено имя пользователя PostgreSQL.");
        }
        var args = new ArrayList<>(List.of("--format=custom", "--no-password", "--host", db.host(),
                "--port", Integer.toString(db.port()), "--username", username, "--file", dump.toString(), "--dbname", db.database()));
        run(tool(bin, "pg_dump"), args, password);
        if (!Files.isRegularFile(dump, LinkOption.NOFOLLOW_LINKS) || Files.size(dump) == 0) {
            throw new BackupProblem("pg_dump не сформировал архив.");
        }
        run(tool(bin, "pg_restore"), List.of("--list", dump.toString()), null);
        // --list checks the TOC, not compressed table data. Decode all blocks too.
        run(tool(bin, "pg_restore"), List.of("--file", WINDOWS ? "NUL" : "/dev/null", dump.toString()), null);
    }

    private static void run(Path executable, List<String> options, String password) throws IOException {
        var command = new ArrayList<String>();
        command.add(executable.toString());
        command.addAll(options);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(executable.getParent().toFile());
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        env.keySet().removeIf(k -> !List.of("systemroot", "windir", "temp", "tmp", "lang", "lc_all").contains(k.toLowerCase(Locale.ROOT)));
        env.put("PGCONNECT_TIMEOUT", "15");
        if (password != null) {
            env.put("PGPASSWORD", password);
        }
        Process process = builder.start();
        try {
            process.getOutputStream().close();
            if (!process.waitFor(Duration.ofMinutes(30).toSeconds(), TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new BackupProblem("Ошибка или тайм-аут " + executable.getFileName()
                        + ". Проверьте версии утилит, подключение, доступ и свободное место.");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BackupProblem("Создание резервной копии прервано.");
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.onExit().join();
            }
            env.remove("PGPASSWORD");
        }
    }
}
