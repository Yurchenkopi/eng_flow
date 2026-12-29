package ru.yurch.engflow.service;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UniversalLetterComposerTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 29);

    private static RfqDocuments.Recipient recipient(String email, String name, String company) {
        return new RfqDocuments.Recipient(email, name, null, null, company);
    }

    @Test
    void personalizedTextIsRenderedOnceWithSafeEmphasisAndNoProcurementInformation() {
        var to = recipient("TO@example.org", "Иван <А>", "**Орг**");
        var letter = UniversalLetterComposer.render("Документы для {{supplierName}}",
                "**{{greeting}}**\n{{contactName}}, *{{supplierName}}*\n{{date}}: {{userName}}\n{{signature}}",
                to, "Павел", "С уважением,\nПавел", DATE);
        assertThat(letter.subject()).isEqualTo("Документы для **Орг**");
        assertThat(letter.plain()).isEqualTo("Добрый день, Иван <А>!\nИван <А>, **Орг**\n29.12.2026: Павел\nС уважением,\nПавел");
        assertThat(letter.html()).isEqualTo("<strong>Добрый день, Иван &lt;А&gt;!</strong><br>Иван &lt;А&gt;, "
                + "<em>**Орг**</em><br>29.12.2026: Павел<br>С уважением,<br>Павел").doesNotContain("{{", "<table");
        assertThat(UniversalLetterComposer.render("Тема", "{{contactName}}", recipient("to@example.org", "{{greeting}}", ""),
                "Павел", "", DATE).plain()).isEqualTo("{{greeting}}");
    }

    @Test
    void noSignatureAndNeutralGreetingOrAutomaticSignatureOnceWithEscapedContent() {
        var to = recipient("to@example.org", "", "");
        var neutral = UniversalLetterComposer.render("Тема", "{{greeting}}", to, "Павел", "", DATE);
        assertThat(neutral.html()).isEqualTo("Добрый день!");
        assertThat(UniversalLetterComposer.render("Тема", "Картинка: <img>\r\nПриложение", to,
                "Павел", "Иван & Оля", DATE).html())
                .isEqualTo("Картинка: &lt;img&gt;<br>Приложение<br><br>Иван &amp; Оля");
        assertThat(UniversalLetterComposer.render("Тема", "{{signature}}", to, "Павел", "**подпись**", DATE).html())
                .isEqualTo("**подпись**");
    }

    @Test
    void onlyUniversalVariablesAndSingleLineHeadersAndBoundedRenderedOutputAreAccepted() {
        var to = recipient("to@example.org", "Иван", "");
        var invalidVariables = List.of("{{items}}", "{{contractNumber}}", "{{projectDesignation}}", "{{typo}}", "{{date}", "{{{date}}}",
                "{{date}}}");
        for (String invalid : invalidVariables) {
            assertThatThrownBy(() -> UniversalLetterComposer.render("Тема", invalid, to, "Автор", "", DATE))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> UniversalLetterComposer.render("{{userName}}", "Текст", to, "Автор\nX-Test: z", "", DATE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UniversalLetterComposer.render("Тема", "{{signature}}".repeat(200), to, "", "x".repeat(8000), DATE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bulkDelimitersOrderingAndDuplicateFeedbackApplyAcrossAllInputSources() {
        var first = recipient("first@example.org", "Анна", "");
        assertThat(UniversalLetterComposer.recipients(List.of(first), "b@example.org, c@example.org;\nd@example.org\r\n"))
                .extracting(RfqDocuments.Recipient::email)
                .containsExactly("first@example.org", "b@example.org", "c@example.org", "d@example.org");
        assertThatThrownBy(() -> UniversalLetterComposer.recipients(List.of(first), " FIRST@example.org "))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Повторяющийся адрес");
        assertThatThrownBy(() -> UniversalLetterComposer.recipients(List.of(), "not-an-address"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UniversalLetterComposer.recipients(List.of(), ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UniversalLetterComposer.recipients(List.of(recipient("first@example.org", "Имя\nBcc: другой", "")), ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inlineImageIsRenderedOnlyFromAnAuthoredBodyMarker() {
        var to = recipient("to@example.org", "{{image}}", "<img src=\"cid:engflow-inline-image\">");
        var letter = UniversalLetterComposer.render("Документы", "{{contactName}}\n{{supplierName}}\n{{image}}\n{{signature}}",
                to, "Иван", "{{image}}", DATE);
        assertThat(letter.html()).containsOnlyOnce(UniversalLetterComposer.INLINE_HTML)
                .contains("&lt;img", "{{image}}").contains("width=\"700\"");
        assertThat(letter.plain()).contains("[Изображение: открытка]");
        assertThatThrownBy(() -> UniversalLetterComposer.validate("{{image}}", "Текст")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UniversalLetterComposer.validate("Тема", "{{image}} {{image}}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(UniversalLetterComposer.render("Тема", "{{image}}", to, "", "", DATE).html())
                .isEqualTo(UniversalLetterComposer.INLINE_HTML);
    }

    @Test
    void inlineImageHasResponsiveWidthAndCompactOptionalSignature() {
        var to = recipient("to@example.org", "", "");
        var automatic = UniversalLetterComposer.render("Тема", "{{image}}", to, "Павел", "С уважением,\nПавел & коллеги", DATE);
        String expected = UniversalLetterComposer.INLINE_HTML + "<div style=\"padding-top:12px\">С уважением,<br>Павел &amp; коллеги</div>";
        assertThat(automatic.html()).isEqualTo(expected).contains("width=\"700\"", "width:100%;max-width:700px;height:auto");
        assertThat(automatic.plain()).isEqualTo("[Изображение: открытка]\n\nС уважением,\nПавел & коллеги");
        assertThat(UniversalLetterComposer.render("Тема", "{{image}}\n\n{{signature}}", to,
                "Павел", "С уважением,\nПавел & коллеги", DATE).html()).isEqualTo(expected);
        assertThat(UniversalLetterComposer.render("Тема", "{{image}}\n{{signature}}", to, "Павел", "", DATE).html())
                .isEqualTo(UniversalLetterComposer.INLINE_HTML);
        assertThat(UniversalLetterComposer.render("Тема", "{{image}}\nДополнение", to, "Павел", "Подпись", DATE).html())
                .isEqualTo(UniversalLetterComposer.INLINE_HTML + "<br>Дополнение<br><br>Подпись");
    }
}
