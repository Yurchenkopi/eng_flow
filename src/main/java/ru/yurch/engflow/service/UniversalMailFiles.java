package ru.yurch.engflow.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.multipart.MultipartFile;
import ru.yurch.engflow.mail.MailTransport.Attachment;
import ru.yurch.engflow.service.UniversalMailService.FileInfo;

/**
 * Attachment bytes belong to the batch. No files need to be written to the
 * filesystem.
 */
final class UniversalMailFiles {

    private static final int MIB = 1024 * 1024;
    private static final int MAX_FILE = 10 * MIB;
    private static final int MAX_SUM = 16 * MIB;
    private static final Map<String, String> TYPES = Map.of(
            "pdf", "application/pdf", "jpg", "image/jpeg", "jpeg", "image/jpeg", "png", "image/png", "zip", "application/zip",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private final JdbcTemplate db;

    UniversalMailFiles(JdbcTemplate db) {
        this.db = db;
    }

    List<FileInfo> list(UUID batch) {
        return db.query("""
                select position_no,filename,size_bytes,inline_image from universal_mail_files where batch_id=? order by position_no
                """, (r, n) -> new FileInfo(r.getInt(1), r.getString(2), r.getLong(3), r.getBoolean(4)), batch);
    }

    List<Attachment> content(UUID batch) {
        return db.query("""
                select filename,content_type,file_bytes,inline_image from universal_mail_files where batch_id=?
                order by inline_image desc,position_no
                """, (r, n) -> new Attachment(r.getString(1), r.getString(2), r.getBytes(3),
                r.getBoolean(4) ? UniversalLetterComposer.INLINE_CID : null), batch);
    }

    Attachment one(UUID batch, int position) {
        return db.query("""
                select filename,content_type,file_bytes,inline_image from universal_mail_files where batch_id=? and position_no=?
                """, (r, n) -> new Attachment(r.getString(1), r.getString(2), r.getBytes(3),
                r.getBoolean(4) ? UniversalLetterComposer.INLINE_CID : null), batch, position).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Вложение не найдено"));
    }

    private static String extension(String filename) {
        if (filename == null || filename.isBlank() || filename.length() > 200 || !filename.equals(filename.strip())
                || filename.startsWith(".") || filename.contains("/") || filename.contains("\\") || filename.contains(":")
                || filename.chars().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
            throw new IllegalArgumentException("Проверьте имя файла вложения");
        }
        int dot = filename.lastIndexOf('.');
        String ext = dot < 1 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!TYPES.containsKey(ext)) {
            throw new IllegalArgumentException("Допустимы только файлы PDF, JPG, JPEG, PNG, XLSX, DOCX и ZIP");
        }
        return ext;
    }

    private static boolean prefix(byte[] value, int... magic) {
        if (value.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if (Byte.toUnsignedInt(value[i]) != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean signature(String extension, byte[] bytes) {
        return switch (extension) {
            case "pdf" -> bytes.length >= 5 && Arrays.equals(bytes, 0, 5, "%PDF-".getBytes(StandardCharsets.US_ASCII), 0, 5);
            case "jpg", "jpeg" -> prefix(bytes, 255, 216, 255);
            case "png" -> prefix(bytes, 137, 80, 78, 71, 13, 10, 26, 10);
            case "zip" -> prefix(bytes, 80, 75, 3, 4) || prefix(bytes, 80, 75, 5, 6);
            case "docx", "xlsx" -> prefix(bytes, 80, 75, 3, 4);
            default -> false;
        };
    }

    private static long checked(long total, long size) {
        if (size <= 0 || size > MAX_FILE) {
            throw new IllegalArgumentException("Размер каждого вложения должен быть от 1 байта до 10 МиБ");
        }
        if (total + size > MAX_SUM) {
            throw new IllegalArgumentException("Общий размер вложений превышает 16 МиБ");
        }
        return total + size;
    }

    /**
     * Check the conservative wire-size bound on PREVIEW, before any recipient can
     * be submitted.
     */
    void checkWireBound(UUID batch, List<UniversalMailService.Rendered> letters) {
        long attached = 0;
        for (var file : list(batch)) {
            long base64 = 4 * ((file.size() + 2) / 3);
            // RFC 2045 wraps at 76 characters. The fixed allowance covers MIME headers,
            // including UTF-8 encoded RFC 2231 filename continuations.
            attached += base64 + 2 * ((base64 + 75) / 76) + 8192;
        }
        for (var letter : letters) {
            long body = letter.plain().getBytes(StandardCharsets.UTF_8).length + letter.html().getBytes(StandardCharsets.UTF_8).length;
            // Worst-case quoted-printable: 3 octets per byte, plus soft breaks.
            if (attached + body * 4 + 16384 > UniversalMailWire.LIMIT) {
                throw new IllegalArgumentException("Письмо с кодированием MIME может превысить 24 МиБ. Уменьшите текст или вложения.");
            }
        }
    }

    private static boolean supplied(MultipartFile file) {
        return file != null && (!file.isEmpty() || file.getOriginalFilename() != null && !file.getOriginalFilename().isBlank());
    }

    /**
     * Do not admit renamed SVG/HTML, unreadable rasters or huge decompressed images
     * into an inline browser preview.
     */
    private static void validateImage(byte[] bytes, String extension) {
        if (!List.of("jpg", "jpeg", "png").contains(extension)) {
            throw new IllegalArgumentException("Встроенная открытка должна быть JPG или PNG");
        }
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                throw new IOException("image format");
            }
            var reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > 20000000) {
                    throw new IllegalArgumentException("Размер изображения превышает 20 мегапикселей");
                }
                if (reader.read(0) == null) {
                    throw new IOException("empty image");
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException | IndexOutOfBoundsException ex) {
            throw new IllegalArgumentException("Не удалось прочитать изображение JPG или PNG");
        }
    }

    private void copy(UUID batch, int position, UUID reuse, int oldPosition, boolean inline) {
        int count = db.update("""
                insert into universal_mail_files(batch_id,position_no,filename,content_type,size_bytes,file_bytes,inline_image)
                select ?,?,filename,content_type,size_bytes,file_bytes,inline_image
                from universal_mail_files where batch_id=? and position_no=? and inline_image=?
                """, batch, position, reuse, oldPosition, inline);
        if (count != 1) {
            throw new IllegalArgumentException("Проверьте список исходных вложений");
        }
    }

    private void saveUpload(UUID batch, int position, MultipartFile file, boolean inline) {
        String name = file.getOriginalFilename();
        String ext = extension(name);
        try (var stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes((int) file.getSize() + 1);
            if (bytes.length != file.getSize() || !signature(ext, bytes)) {
                throw new IllegalArgumentException("Содержимое файла не соответствует указанным размеру или формату: " + name);
            }
            if (inline) {
                validateImage(bytes, ext);
            }
            db.update("""
                    insert into universal_mail_files(batch_id,position_no,filename,content_type,size_bytes,file_bytes,inline_image)
                    values(?,?,?,?,?,?,?)
                    """, batch, position, name, TYPES.get(ext), bytes.length, bytes, inline);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Не удалось прочитать вложение: " + name);
        }
    }

    void save(
            UUID batch,
            List<MultipartFile> uploads,
            UUID reuse,
            List<Integer> retained,
            MultipartFile inlineUpload,
            boolean retainInline) {
        var incoming = new ArrayList<MultipartFile>();
        for (var file : uploads == null ? List.<MultipartFile>of() : uploads) {
            if (supplied(file)) {
                incoming.add(file);
            }
        }
        var keep = retained == null ? List.<Integer>of() : retained;
        var available = reuse == null ? List.<FileInfo>of() : list(reuse);
        boolean uploadImage = supplied(inlineUpload);
        if (retainInline && uploadImage) {
            throw new IllegalArgumentException("Выберите либо новую открытку, либо исходное изображение");
        }
        if (keep.size() + incoming.size() + (uploadImage || retainInline ? 1 : 0) > 10
                || new HashSet<>(keep).size() != keep.size()) {
            throw new IllegalArgumentException("Выберите до 10 вложений, включая открытку, без повторного выбора файла");
        }
        long total = 0;
        int position = 0;
        // The inline image is the first binary MIME part. Preserve order when
        // restoring the immutable wire snapshot; old batches still use their
        // original positions because inline_image defaults to false.
        if (retainInline) {
            var original = available.stream().filter(FileInfo::inlineImage).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Исходное изображение недоступно"));
            total = checked(total, original.size());
            copy(batch, ++position, reuse, original.position(), true);
        } else if (uploadImage) {
            total = checked(total, inlineUpload.getSize());
            saveUpload(batch, ++position, inlineUpload, true);
        }
        for (Integer old : keep) {
            var info = available.stream().filter(f -> old != null && f.position() == old.intValue() && !f.inlineImage()).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Проверьте список исходных вложений"));
            total = checked(total, info.size());
            copy(batch, ++position, reuse, old, false);
        }
        for (var file : incoming) {
            total = checked(total, file.getSize());
            saveUpload(batch, ++position, file, false);
        }
    }
}
