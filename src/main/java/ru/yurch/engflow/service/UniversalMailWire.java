package ru.yurch.engflow.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import ru.yurch.engflow.mail.MailTransport.Attachment;

/**
 * An exact replay of MIME (including Message-ID, Date, boundaries and encoded
 * headers) WITHOUT storing the same attachment data for every addressee. Only
 * literal ranges between immutable attachment bodies are saved. The encoder
 * matches Jakarta Mail's RFC 2045 base64 transfer encoding.
 */
final class UniversalMailWire {

    private static final Base64.Encoder ENCODER = Base64.getMimeEncoder(76, new byte[]{13, 10});
    static final int LIMIT = 24 * 1024 * 1024;

    private UniversalMailWire() {
    }

    static byte[] pack(byte[] mime, List<Attachment> attachments) {
        if (mime.length > LIMIT) {
            throw new IllegalArgumentException("Размер готового письма превышает 24 МиБ");
        }
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeInt(attachments.size());
            int start = 0;
            for (var file : attachments) {
                byte[] encoded = ENCODER.encode(file.data());
                int offset = attachment(mime, start, encoded);
                out.writeInt(offset - start);
                out.write(mime, start, offset - start);
                start = offset + encoded.length;
            }
            out.write(mime, start, mime.length - start);
            return bytes.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Не удалось сохранить снимок письма", ex);
        }
    }

    private static int attachment(byte[] mime, int start, byte[] encoded) {
        for (int i = start + 4; i <= mime.length - encoded.length; i++) {
            if (mime[i - 4] == 13 && mime[i - 3] == 10 && mime[i - 2] == 13 && mime[i - 1] == 10
                    && Arrays.equals(mime, i, i + encoded.length, encoded, 0, encoded.length)) {
                return i;
            }
        }
        throw new IllegalStateException("Не удалось подтвердить снимок вложения. Письмо не отправлено");
    }

    static byte[] restore(byte[] parts, List<Attachment> files) {
        try {
            var in = new DataInputStream(new ByteArrayInputStream(parts));
            if (in.readInt() != files.size()) {
                throw new IOException("attachment count");
            }
            var out = new ByteArrayOutputStream();
            for (var file : files) {
                int length = in.readInt();
                if (length < 0 || length > in.available() || length > LIMIT - out.size()) {
                    throw new IOException("part length");
                }
                out.write(in.readNBytes(length));
                byte[] encoded = ENCODER.encode(file.data());
                if (encoded.length > LIMIT - out.size()) {
                    throw new IOException("encoded length");
                }
                out.write(encoded);
            }
            if (in.available() > LIMIT - out.size()) {
                throw new IOException("tail length");
            }
            in.transferTo(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Не удалось восстановить исходное письмо", ex);
        }
    }
}
