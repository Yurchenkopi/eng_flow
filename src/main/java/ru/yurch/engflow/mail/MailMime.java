package ru.yurch.engflow.mail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.MimeMessageHelper;

final class MailMime {

    private static final String UTF8 = StandardCharsets.UTF_8.name();

    private MailMime() {
    }

    static MailTransport.Prepared prepare(
            MailAccountService.Settings settings,
            List<String> to,
            String recipientName,
            String subject,
            String plain,
            String html,
            List<MailTransport.Attachment> attachments) {
        return prepare(settings, to, recipientName, subject, plain, html, attachments, false);
    }

    static MailTransport.Prepared prepare(
            MailAccountService.Settings settings,
            List<String> to,
            String recipientName,
            String subject,
            String plain,
            String html,
            List<MailTransport.Attachment> attachments,
            boolean base64Attachments) {
        if (to == null || to.isEmpty() || attachments == null) {
            throw new IllegalArgumentException("Проверьте адреса и список вложений.");
        }
        try {
            MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
            long inlineCount = attachments.stream().filter(file -> file.contentId() != null).count();
            if (inlineCount > 1 || inlineCount > 0 && !base64Attachments) {
                throw new IllegalArgumentException("Некорректное встроенное изображение");
            }
            int mode = inlineCount > 0 ? MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED : MimeMessageHelper.MULTIPART_MODE_MIXED;
            MimeMessageHelper helper = new MimeMessageHelper(message, mode, UTF8);
            InternetAddress from = mailbox(settings.email(), settings.senderName());
            helper.setFrom(from);
            helper.setReplyTo(from);
            InternetAddress[] recipients = new InternetAddress[to.size()];
            for (int i = 0; i < to.size(); i++) {
                recipients[i] = mailbox(to.get(i), recipientName);
            }
            validateRecipients(recipients);
            helper.setTo(recipients);
            helper.setSubject(header(subject));
            helper.setSentDate(new Date());
            helper.setText(wireText(plain), wireText(html));
            helper.setEncodeFilenames(false);
            for (MailTransport.Attachment file : attachments) {
                MimeMultipart parts;
                if (file.contentId() != null) {
                    if (!file.contentId().matches("[A-Za-z0-9._@-]{1,128}")
                            || !List.of("image/jpeg", "image/png").contains(file.contentType())
                            || html == null || !html.contains("src=\"cid:" + file.contentId() + "\"")) {
                        throw new IllegalArgumentException("Некорректное встроенное изображение");
                    }
                    helper.addInline(file.contentId(), header(file.filename()), new ByteArrayResource(file.data()), file.contentType());
                    parts = helper.getMimeMultipart();
                } else {
                    helper.addAttachment(header(file.filename()), new ByteArrayResource(file.data()), header(file.contentType()));
                    parts = helper.getRootMimeMultipart();
                }
                if (base64Attachments) {
                    parts.getBodyPart(parts.getCount() - 1).setHeader("Content-Transfer-Encoding", "base64");
                }
            }
            message.saveChanges();
            String domain = from.getAddress().substring(from.getAddress().lastIndexOf('@') + 1);
            String id = "<" + UUID.randomUUID() + "@" + domain + ">";
            message.setHeader("Message-ID", id);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            message.writeTo(bytes);
            return new MailTransport.Prepared(id, bytes.toByteArray());
        } catch (MessagingException | IOException ex) {
            throw new IllegalArgumentException("Не удалось подготовить письмо. Проверьте адреса и поля письма.");
        }
    }

    static MimeMessage read(Session session, MailTransport.Prepared prepared, MailAccountService.Settings settings)
            throws MessagingException {
        MimeMessage message = new MimeMessage(session, new ByteArrayInputStream(prepared.mime()));
        Address[] recipients = message.getAllRecipients();
        Address[] from = message.getFrom();
        Address[] to = message.getRecipients(Message.RecipientType.TO);
        if (!prepared.messageId().equals(message.getMessageID()) || from == null || from.length != 1
                || !(from[0] instanceof InternetAddress sender) || !settings.email().equalsIgnoreCase(sender.getAddress())
                || to == null || to.length == 0 || recipients == null || recipients.length != to.length
                || message.getHeader("Cc") != null || message.getHeader("Bcc") != null) {
            throw new MessagingException("Неверный снимок письма.");
        }
        validateRecipients(to);
        return message;
    }

    private static void validateRecipients(Address[] addresses) throws MessagingException {
        var seen = new HashSet<String>();
        for (Address address : addresses) {
            if (!(address instanceof InternetAddress recipient) || recipient.isGroup()) {
                throw new MessagingException("Укажите отдельные адреса получателей.");
            }
            recipient.validate();
            if (!seen.add(recipient.getAddress().toLowerCase(Locale.ROOT))) {
                throw new MessagingException("Адрес получателя указан дважды.");
            }
        }
    }

    private static InternetAddress mailbox(String raw, String name) throws MessagingException, IOException {
        String address = header(raw).trim();
        InternetAddress mailbox = new InternetAddress(address, true);
        mailbox.validate();
        if (mailbox.isGroup() || !address.equals(mailbox.getAddress())) {
            throw new MessagingException("Требуется один адрес.");
        }
        if (name != null && !name.isBlank()) {
            mailbox.setPersonal(header(name), UTF8);
        }
        return mailbox;
    }

    private static String header(String value) {
        if (value == null || value.chars().anyMatch(c -> c < 32 || c == 127)) {
            throw new IllegalArgumentException("Недопустимый заголовок письма.");
        }
        return value;
    }

    private static String wireText(String text) {
        return Objects.requireNonNullElse(text, "").replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r\n");
    }
}
