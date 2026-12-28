package ru.yurch.engflow.mail;

import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import ru.yurch.engflow.mail.MailAccountService.Credentials;
import ru.yurch.engflow.mail.MailTransport.CopyMarker;
import ru.yurch.engflow.mail.MailTransport.CopyResult;
import ru.yurch.engflow.mail.MailTransport.CopyStatus;
import ru.yurch.engflow.mail.MailTransport.Prepared;
import ru.yurch.engflow.mail.MailTransport.SmtpResult;
import ru.yurch.engflow.mail.MailTransport.SmtpStatus;

/**
 * Shared 5.2 transport lifecycle for immutable, durably claimed outgoing
 * messages.
 */
@Service
public class OutgoingDelivery {

    public record Submission(SmtpResult smtp, String markerError) {
    }

    private final MailTransport transport;

    public OutgoingDelivery(MailTransport transport) {
        this.transport = transport;
    }

    public Submission send(Credentials credentials, Prepared mail, Predicate<CopyMarker> persistMarker) {
        String markerError = null;
        if (credentials.settings().saveSent()) {
            MailTransport.MarkerResult marker;
            try {
                marker = transport.captureSentMarker(credentials);
            } catch (RuntimeException ex) {
                marker = null;
            }
            if (marker != null && marker.marker() != null) {
                if (!persistMarker.test(marker.marker())) {
                    return null;
                }
            } else {
                markerError = marker == null || marker.error() == null ? "IMAP: не получен маркер папки до отправки." : marker.error();
            }
        }
        try {
            return new Submission(transport.send(credentials, mail), markerError);
        } catch (RuntimeException e) {
            // The final DATA reply may have been lost. Never silently resend the message.
            return new Submission(new SmtpResult(SmtpStatus.UNKNOWN, "Результат не подтверждён. Проверьте отправленные письма"),
                    markerError);
        }
    }

    public CopyResult copy(Credentials credentials, Prepared mail, CopyMarker marker, String markerError) {
        try {
            if (markerError != null) {
                return new CopyResult(CopyStatus.ERROR, markerError + " SMTP принят; повторите только сохранение копии.");
            }
            return marker == null ? transport.saveCopy(credentials, mail) : transport.saveCopy(credentials, mail, marker);
        } catch (RuntimeException e) {
            return new CopyResult(CopyStatus.ERROR, "Копия не подтверждена сервером");
        }
    }
}
