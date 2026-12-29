package ru.yurch.engflow.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.springframework.web.util.HtmlUtils;

/**
 * Text templates, never executable HTML. Only formatting present in the
 * authored source is interpreted.
 */
public final class UniversalLetterComposer {

    public static final List<String> VARIABLES = List.of("greeting", "contactName", "supplierName", "userName", "signature", "date");
    public static final int MAX_RECIPIENTS = 100;
    public static final String INLINE_MARKER = "{{image}}";
    public static final String INLINE_CID = "engflow-inline-image";
    public static final String INLINE_HTML = "<img src=\"cid:" + INLINE_CID
            + "\" alt=\"Открытка\" width=\"700\""
            + " style=\"display:block;width:100%;max-width:700px;height:auto;vertical-align:middle;border:0\">";
    private static final String INLINE_PLAIN = "[Изображение: открытка]";
    private static final Pattern VARIABLE = Pattern.compile("\\{\\{([^{}]*)}}");
    private static final Pattern RICH_VARIABLE = Pattern.compile("\\{\\{image}}[ \\t\\n]*\\{\\{signature}}|\\{\\{([^{}]*)}}");
    private static final Pattern EMPHASIS = Pattern.compile("(?<!\\*)\\*\\*([^*\\r\\n]+)\\*\\*(?!\\*)|(?<!\\*)\\*([^*\\r\\n]+)\\*(?!\\*)");
    private static final int MAX_RENDERED = 200000;

    private UniversalLetterComposer() {
    }

    public static void validate(String subject, String body) {
        if (subject != null && subject.contains(INLINE_MARKER)) {
            throw new IllegalArgumentException("Изображение можно вставить только в текст письма.");
        }
        if (body != null && body.indexOf(INLINE_MARKER) != body.lastIndexOf(INLINE_MARKER)) {
            throw new IllegalArgumentException("Можно вставить только одно изображение.");
        }
        RfqDocuments.validate(subject, body == null ? null : body.replace(INLINE_MARKER, INLINE_PLAIN));
        if (subject.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Недопустимый символ в теме письма");
        }
        if (body.chars().anyMatch(c -> Character.isISOControl(c) && c != '\r' && c != '\n' && c != '\t')) {
            throw new IllegalArgumentException("Недопустимый символ в тексте письма");
        }
        for (String source : List.of(subject, body)) {
            if (source.contains("{{{") || source.contains("}}}")) {
                throw new IllegalArgumentException("Неверная запись переменной шаблона");
            }
            var fields = VARIABLE.matcher(source);
            while (fields.find()) {
                if (!VARIABLES.contains(fields.group(1)) && !"image".equals(fields.group(1))) {
                    throw new IllegalArgumentException("В универсальном письме недоступна переменная " + fields.group());
                }
            }
        }
    }

    public static List<RfqDocuments.Recipient> recipients(List<RfqDocuments.Recipient> entries, String pasted) {
        if (entries.size() > MAX_RECIPIENTS || (pasted != null && pasted.length() > 32000)) {
            throw new IllegalArgumentException("Слишком большой список получателей");
        }
        var result = new ArrayList<>(entries);
        for (String value : RfqDocuments.clean(pasted).split("[,;\\r\\n]+")) {
            if (!value.isBlank()) {
                result.add(new RfqDocuments.Recipient(value, "", null, null, ""));
            }
        }
        if (result.isEmpty() || result.size() > MAX_RECIPIENTS) {
            throw new IllegalArgumentException("Укажите от 1 до " + MAX_RECIPIENTS + " получателей");
        }
        var seen = new HashSet<String>();
        for (var to : result) {
            try {
                var address = new InternetAddress(to.email(), true);
                address.validate();
                if (address.isGroup() || !address.getAddress().equals(to.email()) || to.name().chars().anyMatch(Character::isISOControl)) {
                    throw new IllegalArgumentException("Проверьте адрес и имя получателя");
                }
            } catch (AddressException ex) {
                throw new IllegalArgumentException("Проверьте адрес получателя");
            }
            if (!seen.add(to.email())) {
                throw new IllegalArgumentException("Повторяющийся адрес: " + to.email());
            }
        }
        return List.copyOf(result);
    }

    public static RfqDocuments.Letter render(
            String subject,
            String body,
            RfqDocuments.Recipient to,
            String userName,
            String signature,
            LocalDate date) {
        validate(subject, body);
        var values = RfqDocuments.values(to.name(), to.supplier(), new RfqDocuments.Context("", "", userName, signature, date));
        var title = new StringBuilder();
        expand(title, subject, values, false);
        if (title.isEmpty() || title.toString().isBlank() || title.length() > 512 || title.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Проверьте сформированную тему письма");
        }
        String source = body.replace("\r\n", "\n").replace('\r', '\n');
        if (!values.get("signature").isBlank() && !source.contains("{{signature}}")) {
            source += "\n\n{{signature}}";
        }
        var plain = new StringBuilder();
        var html = new StringBuilder();
        var emphasis = EMPHASIS.matcher(source);
        int start = 0;
        while (emphasis.find()) {
            appendBoth(plain, html, source.substring(start, emphasis.start()), values);
            boolean bold = emphasis.group(1) != null;
            html.append(bold ? "<strong>" : "<em>");
            appendBoth(plain, html, emphasis.group(bold ? 1 : 2), values);
            html.append(bold ? "</strong>" : "</em>");
            start = emphasis.end();
        }
        appendBoth(plain, html, source.substring(start), values);
        return new RfqDocuments.Letter(title.toString(), plain.toString(), html.toString());
    }

    private static void appendBoth(StringBuilder plain, StringBuilder html, String source, Map<String, String> values) {
        expand(plain, source, values, false);
        expand(html, source, values, true);
    }

    private static void expand(StringBuilder out, String source, Map<String, String> values, boolean rich) {
        var matcher = (rich ? RICH_VARIABLE : VARIABLE).matcher(source);
        int start = 0;
        while (matcher.find()) {
            append(out, source.substring(start, matcher.start()), rich);
            if (rich && matcher.group(1) == null) {
                // A block image already ends the line; do not insert extra blank lines before
                // the signature.
                out.append(INLINE_HTML);
                if (!values.get("signature").isBlank()) {
                    out.append("<div style=\"padding-top:12px\">");
                    append(out, values.get("signature"), true);
                    out.append("</div>");
                }
            } else if (INLINE_MARKER.equals(matcher.group())) {
                // Only this literal authored token can introduce the constant HTML element.
                out.append(rich ? INLINE_HTML : INLINE_PLAIN);
            } else {
                append(out, values.get(matcher.group(1)), rich);
            }
            start = matcher.end();
        }
        append(out, source.substring(start), rich);
    }

    private static void append(StringBuilder out, String value, boolean rich) {
        out.append(rich ? HtmlUtils.htmlEscape(value).replace("\r\n", "\n").replace('\r', '\n').replace("\n", "<br>") : value);
        if (out.length() > MAX_RENDERED) {
            throw new IllegalArgumentException("Слишком большой текст письма после подстановки переменных");
        }
    }
}
