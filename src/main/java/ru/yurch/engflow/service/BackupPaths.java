package ru.yurch.engflow.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class BackupPaths {

    static final LinkOption NO_LINK = LinkOption.NOFOLLOW_LINKS;

    private BackupPaths() {
    }

    static Path repository(String setting, Path storage, Path legacy) throws IOException {
        if (setting == null || setting.isBlank() || !Path.of(setting).isAbsolute()) {
            throw new BackupProblem("Укажите абсолютный ENGFLOW_BACKUP_ROOT и создайте закрытый каталог резервных копий.");
        }
        Path root = Path.of(setting).normalize();
        Path working = Path.of("").toAbsolutePath().normalize();
        if (overlaps(root, storage) || overlaps(root, legacy) || overlaps(root, working)
                || working.startsWith(storage) || working.startsWith(legacy) || storage.startsWith(legacy) && !storage.equals(legacy)) {
            throw new BackupProblem("Каталог копий, рабочий каталог и хранилища не должны перекрываться.");
        }
        if (!directory(root) || !Files.isWritable(root)) {
            throw new BackupProblem("Каталог резервных копий не существует или недоступен для записи.");
        }
        privateDirectory(root);
        return root;
    }

    static boolean overlaps(Path first, Path second) {
        return first.startsWith(second) || second.startsWith(first);
    }

    static boolean directory(Path path) throws IOException {
        Path current = path.getRoot();
        if (current == null) {
            throw new IOException("absolute path required");
        }
        for (Path component : path) {
            current = current.resolve(component);
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(current, BasicFileAttributes.class, NO_LINK);
            } catch (NoSuchFileException ex) {
                return false;
            }
            if (!attrs.isDirectory() || attrs.isSymbolicLink() || attrs.isOther() || reparse(current)
                    || !current.equals(current.toRealPath())) {
                throw new BackupProblem("В пути хранилища обнаружена ссылка, точка перенаправления или не каталог.");
            }
        }
        return true;
    }

    static boolean reparse(Path path) throws IOException {
        return java.io.File.separatorChar == '\\' && (((Integer) Files.getAttribute(path, "dos:attributes", NO_LINK)) & 0x400) != 0;
    }

    static void privateDirectory(Path root) throws IOException {
        var posix = Files.getFileAttributeView(root, PosixFileAttributeView.class, NO_LINK);
        if (posix != null) {
            Set<PosixFilePermission> perms = posix.readAttributes().permissions();
            if (perms.equals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE))) {
                return;
            }
        } else {
            var view = Files.getFileAttributeView(root, AclFileAttributeView.class, NO_LINK);
            if (view != null) {
                var lookup = root.getFileSystem().getUserPrincipalLookupService();
                Set<UserPrincipal> trusted = new HashSet<>();
                var identity = new com.sun.security.auth.module.NTSystem();
                for (String id : List.of(identity.getDomain() + "\\" + identity.getName(), "NT AUTHORITY\\SYSTEM",
                        "BUILTIN\\Administrators", "BUILTIN\\Администраторы")) {
                    try {
                        trusted.add(lookup.lookupPrincipalByName(id));
                    } catch (IOException ignored) {
                        // Built-in group names may be localized. Unknown principals are never trusted.
                    }
                }
                boolean safe = trusted.contains(view.getOwner()) && view.getAcl().stream()
                        .filter(a -> a.type() == AclEntryType.ALLOW).allMatch(a -> trusted.contains(a.principal()));
                boolean inherits = view.getAcl().stream().anyMatch(a -> a.type() == AclEntryType.ALLOW
                        && a.flags().containsAll(Set.of(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)));
                if (safe && inherits) {
                    return;
                }
            }
        }
        throw new BackupProblem("Закройте доступ к каталогу копий: только учётная запись службы (Linux: chmod 700).");
    }
}
