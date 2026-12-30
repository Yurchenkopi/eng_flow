package ru.yurch.engflow.controller;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.yurch.engflow.mail.MailAccountService;
import ru.yurch.engflow.mail.MailTransport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Actual HTTP through embedded Tomcat, not MockMvc's already parsed multipart.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:letters_http;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
class UniversalMailMultipartHttpTest {

    private static final String BOUNDARY = "engflow-test-multipart-boundary";
    private static final String SUBJECT = "Test {{contactName}}";
    private static final String BODY = "{{image}}";
    private static final Pattern CSRF = Pattern.compile("name=\"csrf-token\" content=\"([^\"]+)\"");
    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate db;
    @MockitoBean
    private MailAccountService accounts;
    @MockitoBean
    private MailTransport transport;

    @Test
    void realTomcatAcceptsFortyAndOneHundredManualRecipientsIncludingMultipartImage() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB), "png", bytes);
        byte[] image = bytes.toByteArray();
        when(accounts.currentSettings()).thenReturn(Optional.of(new MailAccountService.Settings(1, "test", "Test",
                "sender@example.test", "login", "local", 1, "TLS", "local", 2, "TLS", true, null)));
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            var login = client.send(HttpRequest.newBuilder(url("/login")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(login.statusCode()).isEqualTo(200);
            String loginToken = csrf(login.body());
            var authenticated = client.send(HttpRequest.newBuilder(url("/login"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("username=test-admin&password=test-admin-password&_csrf="
                            + URLEncoder.encode(loginToken, StandardCharsets.UTF_8)))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(authenticated.statusCode()).isEqualTo(302);
            var editor = client.send(HttpRequest.newBuilder(url("/letters")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(editor.statusCode()).isEqualTo(200);
            String token = csrf(editor.body());
            for (int count : List.of(40, 100)) {
                var response = client.send(HttpRequest.newBuilder(url("/letters/preview"))
                        .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                        .header("X-CSRF-TOKEN", token)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(multipart(count, token, image))).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).as("HTTP status for %s recipients", count).isEqualTo(302);
                String location = response.headers().firstValue("location").orElseThrow();
                UUID id = UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
                var detail = client.send(HttpRequest.newBuilder(url("/letters/" + id)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(detail.statusCode()).isEqualTo(200);
                assertThat(detail.body()).contains("person" + (count - 1) + "@example.test");
                assertThat(db.queryForObject("select count(*) from universal_mail_letters where batch_id=?", Integer.class, id))
                        .isEqualTo(count);
                assertThat(db.queryForObject("select count(*) from universal_mail_letters where batch_id=? and smtp_state='READY'",
                        Integer.class, id)).isEqualTo(count);
                assertThat(db.queryForObject("select file_bytes from universal_mail_files where batch_id=?", byte[].class, id))
                        .isEqualTo(image);
            }
            var tooMany = client.send(HttpRequest.newBuilder(url("/letters/preview"))
                    .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                    .header("X-CSRF-TOKEN", token)
                    .header("X-Letter-Preview", "1")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(multipart(101, token, image))).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(tooMany.statusCode()).isEqualTo(400);
            assertThat(tooMany.body()).contains("person100@example.test", "Слишком большой список получателей");
        }
        assertThat(db.queryForObject("select count(*) from universal_mail_batches", Integer.class)).isEqualTo(2);
        verifyNoInteractions(transport);
    }

    private URI url(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static String csrf(String html) {
        var matcher = CSRF.matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private static byte[] multipart(int count, String token, byte[] image) {
        var out = new StringBuilder();
        for (int i = 0; i < count; i++) {
            field(out, "email", "person" + i + "@example.test");
            field(out, "contactName", "Person " + i);
        }
        field(out, "subject", SUBJECT);
        field(out, "body", BODY);
        field(out, "pasted", "");
        field(out, "signatureId", "0");
        field(out, "_csrf", token);
        out.append("--").append(BOUNDARY).append("\r\nContent-Disposition: form-data; name=\"inlineUpload\"; filename=\"card.png\"\r\n")
                .append("Content-Type: image/png\r\n\r\n");
        var data = new ByteArrayOutputStream();
        data.writeBytes(out.toString().getBytes(StandardCharsets.UTF_8));
        data.writeBytes(image);
        data.writeBytes(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return data.toByteArray();
    }

    private static void field(StringBuilder out, String name, String value) {
        out.append("--").append(BOUNDARY).append("\r\nContent-Disposition: form-data; name=\"").append(name)
                .append("\"\r\n\r\n").append(value).append("\r\n");
    }
}
