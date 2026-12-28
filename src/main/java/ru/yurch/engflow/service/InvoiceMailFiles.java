package ru.yurch.engflow.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import ru.yurch.engflow.mail.MailTransport;
import ru.yurch.engflow.model.SupplierInvoice;
import ru.yurch.engflow.repository.SupplierInvoiceRepository;
import ru.yurch.engflow.security.AccessService;

/**
 * Resolves only the server-side original of an authorized invoice; never
 * accepts a path from the form.
 */
@Service
public class InvoiceMailFiles {

    private final AccessService access;
    private final SupplierInvoiceRepository invoices;
    private final FileStorageService storage;
    private final int maxBytes;

    public InvoiceMailFiles(
            AccessService access,
            SupplierInvoiceRepository invoices,
            FileStorageService storage,
            @Value("${engflow.mail.max-invoice-attachment-bytes:26214400}") int maxBytes) {
        this.access = access;
        this.invoices = invoices;
        this.storage = storage;
        if (maxBytes <= 0 || maxBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Некорректный лимит размера приложений");
        }
        this.maxBytes = maxBytes;
    }

    public record Document(Resource resource, String filename, String contentType) {
    }

    record Original(Document document, long size) {
    }

    List<SupplierInvoice> authorized(Collection<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException("Выберите счета для отправки");
        }
        List<Long> unique = ids.stream().distinct().sorted().toList();
        for (Long id : unique) {
            if (!access.invoice(id)) {
                throw new AccessDeniedException("Нет доступа ко всем выбранным счетам");
            }
        }
        return unique.stream().map(id -> invoices.findWithSupplierById(id)
                .orElseThrow(() -> new IllegalArgumentException("Выбранный счет не найден"))).toList();
    }

    Original inspect(SupplierInvoice invoice) {
        if (!invoice.hasFile() || invoice.getFileOriginalName() == null || invoice.getFileOriginalName().isBlank()) {
            return null;
        }
        try {
            Resource resource = storage.resource(invoice.getFileStorageName());
            if (!resource.isReadable() || !resource.isFile() || !resource.getFile().isFile()) {
                return null;
            }
            long size = resource.contentLength();
            if (size <= 0) {
                return null;
            }
            var doc = new Document(resource, invoice.getFileOriginalName(), contentType(invoice.getFileContentType()));
            return new Original(doc, size);
        } catch (IOException | IllegalArgumentException | SecurityException ex) {
            return null;
        }
    }

    private static String contentType(String value) {
        if (value != null && value.chars().noneMatch(c -> c < 32 || c == 127)) {
            try {
                var type = MediaType.parseMediaType(value);
                if (type.isConcrete()) {
                    return new MediaType(type.getType(), type.getSubtype()).toString();
                }
            } catch (IllegalArgumentException ex) {
                // Older uploads may have incomplete media types.
            }
        }
        return MediaType.APPLICATION_OCTET_STREAM_VALUE;
    }

    private static IllegalArgumentException unavailable(SupplierInvoice invoice) {
        return new IllegalArgumentException("Файл недоступен: " + InvoiceLetterComposer.label(invoice)
                + ". Проверьте вложение или исключите этот счет из выбора.");
    }

    public Document document(long invoiceId) {
        SupplierInvoice invoice = authorized(List.of(invoiceId)).getFirst();
        Original original = inspect(invoice);
        if (original == null) {
            throw unavailable(invoice);
        }
        return original.document();
    }

    public Resource file(long invoiceId) {
        return document(invoiceId).resource();
    }

    public List<MailTransport.Attachment> attachments(Collection<Long> ids) {
        List<SupplierInvoice> headers = authorized(ids);
        List<MailTransport.Attachment> attachments = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        long remaining = maxBytes;
        for (SupplierInvoice invoice : headers) {
            Original original = inspect(invoice);
            if (original == null) {
                throw unavailable(invoice);
            }
            if (!seen.add(invoice.getFileStorageName())) {
                continue;
            }
            if (original.size() > remaining) {
                throw new IllegalArgumentException("Вложения слишком велики для одного письма. Разделите выбранные счета.");
            }
            Document doc = original.document();
            try (InputStream input = doc.resource().getInputStream()) {
                // Bounded even if an original is replaced between the metadata check and the
                // read.
                byte[] bytes = input.readNBytes(Math.toIntExact(original.size()) + 1);
                if (bytes.length != original.size()) {
                    throw unavailable(invoice);
                }
                attachments.add(new MailTransport.Attachment(doc.filename(), doc.contentType(), bytes));
                remaining -= bytes.length;
            } catch (IOException ex) {
                throw unavailable(invoice);
            }
        }
        return List.copyOf(attachments);
    }
}
