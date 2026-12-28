package ru.yurch.engflow.mail;

import java.util.Arrays;
import java.util.function.BooleanSupplier;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.HeaderTerm;
import org.eclipse.angus.mail.iap.ProtocolException;
import org.eclipse.angus.mail.iap.Response;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.IMAPStore;
import org.eclipse.angus.mail.imap.protocol.IMAPProtocol;
import org.eclipse.angus.mail.imap.protocol.IMAPResponse;
import org.eclipse.angus.mail.imap.protocol.ListInfo;
import org.eclipse.angus.mail.imap.protocol.Status;

final class SentCopies {

    private SentCopies() {
    }

    static final class NoSentFolder extends MessagingException {

        private static final long serialVersionUID = 1L;
    }

    static final class UnconfirmedSearch extends MessagingException {

        private static final long serialVersionUID = 1L;

        UnconfirmedSearch(String code) {
            super(code);
        }
    }

    static Folder folder(Store store, String manual) throws MessagingException {
        if (manual != null && !manual.isBlank()) {
            Folder configured = store.getFolder(manual);
            if (!"INBOX".equalsIgnoreCase(manual) && configured.exists() && (configured.getType() & Folder.HOLDS_MESSAGES) != 0) {
                return configured;
            }
            throw new NoSentFolder();
        }
        Folder root = store.getDefaultFolder();
        if (root instanceof IMAPFolder imapRoot && store instanceof IMAPStore imapStore && imapStore.hasCapability("SPECIAL-USE")) {
            String name = (String) imapRoot.doCommand(SentCopies::specialName);
            if ("".equals(name)) {
                throw new NoSentFolder();
            }
            if (name != null) {
                return store.getFolder(name);
            }
        }
        Folder selected = null;
        for (Folder entry : root.list("*")) {
            if (entry instanceof IMAPFolder imap && Arrays.stream(imap.getAttributes()).anyMatch("\\Sent"::equalsIgnoreCase)
                    && (entry.getType() & Folder.HOLDS_MESSAGES) != 0) {
                if (selected != null) {
                    throw new NoSentFolder();
                }
                selected = entry;
            }
        }
        if (selected == null) {
            throw new NoSentFolder();
        }
        return selected;
    }

    // RFC 6154 does not require the server to send special-use attributes in
    // ordinary LIST responses.
    static String specialName(IMAPProtocol protocol) throws ProtocolException {
        Response[] responses = protocol.command("LIST (SPECIAL-USE) \"\" \"*\"", null);
        Response finalReply = responses[responses.length - 1];
        String name = null;
        if (finalReply.isOK()) {
            for (int i = 0; i < responses.length; i++) {
                if (responses[i] instanceof IMAPResponse entry && entry.keyEquals("LIST")) {
                    ListInfo info = new ListInfo(entry);
                    if (info.canOpen && info.attrs != null && Arrays.stream(info.attrs).anyMatch("\\Sent"::equalsIgnoreCase)) {
                        name = name == null || name.equals(info.name) ? info.name : "";
                    }
                    responses[i] = null;
                }
            }
        }
        protocol.notifyResponseHandlers(responses);
        if (!finalReply.isBAD() && !finalReply.isNO()) {
            protocol.handleResult(finalReply);
        }
        return name;
    }

    static final class MarkerUnavailable extends MessagingException {

        private static final long serialVersionUID = 1L;

        MarkerUnavailable(String code) {
            super(code);
        }
    }

    record Cursor(String folder, long validity, long next) {
    }

    private static Cursor snapshot(IMAPFolder sent, ImapProgress progress, BooleanSupplier expired)
            throws MessagingException {
        ensureActive(expired);
        progress.phase("UIDNEXT/STATUS");
        // STATUS on an unselected folder is fresh and does not enumerate its messages.
        try {
            Status status = (Status) sent.doCommand(protocol -> protocol.status(sent.getFullName(),
                    new String[]{"UIDVALIDITY", "UIDNEXT"}));
            if (status != null && validCursor(status.uidvalidity, status.uidnext)) {
                return new Cursor(sent.getFullName(), status.uidvalidity, status.uidnext);
            }
        } catch (MessagingException ex) {
            ensureActive(expired);
        }
        progress.phase("UIDNEXT/SELECT");
        sent.open(Folder.READ_ONLY);
        try {
            if (!validCursor(sent.getUIDValidity(), sent.getUIDNext())) {
                throw new MarkerUnavailable("UIDNEXT");
            }
            return new Cursor(sent.getFullName(), sent.getUIDValidity(), sent.getUIDNext());
        } finally {
            sent.close(false);
        }
    }

    private static boolean validCursor(long validity, long next) {
        return validity > 0 && validity <= 4294967295L && next > 0 && next <= 4294967295L;
    }

    static Cursor capture(Store store, String folderName, ImapProgress progress, BooleanSupplier expired)
            throws MessagingException {
        progress.phase("выбор папки");
        Folder folder = folder(store, folderName);
        if (!(folder instanceof IMAPFolder imap)) {
            throw new MarkerUnavailable("FOLDER");
        }
        return snapshot(imap, progress, expired);
    }

    static void saveFresh(
            Store store,
            MailTransport.CopyMarker marker,
            MimeMessage message,
            long[] waits,
            BooleanSupplier expired,
            ImapProgress progress) throws MessagingException {
        progress.phase("ожидание серверной копии");
        // A pre-SMTP marker proves the old part of Sent cannot hold this unique
        // Message-ID. Give possible automatic delivery copy time to appear.
        for (long millis : waits) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new MessagingException("Ожидание копии прервано.");
            }
        }
        ensureActive(expired);
        progress.phase("исходная папка");
        Folder target = store.getFolder(marker.folder());
        if (!(target instanceof IMAPFolder sent) || "INBOX".equalsIgnoreCase(target.getFullName())) {
            throw new MarkerUnavailable("FOLDER");
        }
        long first = marker.nextUid();
        // Normally only a fresh STATUS is needed (the interval is empty). No
        // SEARCH, SELECT, or FETCH of older messages is necessary.
        for (int pass = 0; pass < 3; pass++) {
            Cursor current = snapshot(sent, progress, expired);
            if (current.validity() != marker.uidValidity() || current.next() < first) {
                throw new MarkerUnavailable("UIDVALIDITY");
            }
            if (current.next() == first) {
                ensureActive(expired);
                progress.phase("APPEND");
                message.setFlag(Flags.Flag.SEEN, true);
                sent.appendMessages(new Message[]{message});
                progress.confirm();
                return;
            }
            progress.phase("SELECT новых UID");
            sent.open(Folder.READ_ONLY);
            try {
                if (sent.getUIDValidity() != marker.uidValidity() || sent.getUIDNext() < current.next()) {
                    throw new MarkerUnavailable("UIDVALIDITY");
                }
                long next = sent.getUIDNext();
                long low = first;
                if (next - low > 10000) {
                    throw new MarkerUnavailable("RANGE-LIMIT");
                }
                progress.phase("FETCH новых UID");
                String messageId = message.getMessageID();
                SentCopyLookup.Result result = (SentCopyLookup.Result) sent.doCommand(
                        protocol -> SentCopyLookup.findRange(protocol, low, next - 1, messageId, expired));
                if (!result.confirmed()) {
                    throw new UnconfirmedSearch(result.failure());
                }
                if (result.found()) {
                    progress.confirm();
                    return;
                }
                first = next;
            } finally {
                progress.phase("закрытие папки");
                try {
                    sent.close(false);
                } catch (MessagingException ex) {
                    if (!progress.confirmed()) {
                        throw ex;
                    }
                }
            }
            // Recheck STATUS immediately before APPEND. Scan only additional
            // UIDs assigned while the previous lookup was in progress.
        }
        throw new UnconfirmedSearch("RANGE-CHANGED");
    }

    static void save(Store store, String folderName, MimeMessage message, long[] waits) throws MessagingException {
        save(store, folderName, message, waits, () -> false, false);
    }

    static void save(Store store, String folderName, MimeMessage message, long[] waits, BooleanSupplier expired)
            throws MessagingException {
        save(store, folderName, message, waits, expired, false);
    }

    static void save(Store store, String folderName, MimeMessage message, long[] waits, BooleanSupplier expired, boolean dateFirst)
            throws MessagingException {
        save(store, folderName, message, waits, expired, dateFirst, new ImapProgress());
    }

    static void save(
            Store store,
            String folderName,
            MimeMessage message,
            long[] waits,
            BooleanSupplier expired,
            boolean dateFirst,
            ImapProgress progress) throws MessagingException {
        ensureActive(expired);
        progress.phase("выбор папки");
        Folder sent = folder(store, folderName);
        ensureActive(expired);
        progress.phase("SELECT для резервного поиска");
        sent.open(Folder.READ_WRITE);
        try {
            ensureActive(expired);
            progress.phase("резервный SEARCH/FETCH");
            if (exists(sent, message, expired, dateFirst)) {
                progress.confirm();
                return;
            }
            for (long millis : waits) {
                try {
                    Thread.sleep(millis);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new MessagingException("Ожидание копии прервано.");
                }
                ensureActive(expired);
                progress.phase("резервный SEARCH/FETCH");
                if (exists(sent, message, expired, dateFirst)) {
                    progress.confirm();
                    return;
                }
            }
            ensureActive(expired);
            message.setFlag(Flags.Flag.SEEN, true);
            ensureActive(expired);
            progress.phase("APPEND");
            sent.appendMessages(new Message[]{message});
            progress.confirm();
        } finally {
            progress.phase("закрытие папки");
            try {
                sent.close(false);
            } catch (MessagingException ignored) {
                // Never expunge. A lost CLOSE reply is not a failed APPEND.
            }
        }
    }

    static void ensureActive(BooleanSupplier expired) throws MessagingException {
        if (expired.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new MessagingException("Время ожидания IMAP истекло.");
        }
    }

    private static boolean exists(Folder sent, MimeMessage message, BooleanSupplier expired, boolean dateFirst)
            throws MessagingException {
        String id = message.getMessageID();
        if (sent instanceof IMAPFolder imap) {
            var sentDate = message.getSentDate();
            SentCopyLookup.Result result;
            try {
                result = (SentCopyLookup.Result) imap.doCommand(
                        protocol -> SentCopyLookup.find(protocol, id, sentDate, dateFirst, expired));
            } catch (MessagingException ex) {
                throw new UnconfirmedSearch("CONNECTION");
            }
            if (!result.confirmed()) {
                throw new UnconfirmedSearch(result.failure());
            }
            return result.found();
        }
        // Non-IMAP folders are used only by local tests.
        for (Message candidate : sent.search(new HeaderTerm("Message-ID", id))) {
            String[] ids = candidate.getHeader("Message-ID");
            if (ids != null && Arrays.stream(ids).anyMatch(id::equals)) {
                return true;
            }
        }
        return false;
    }
}
