package ru.yurch.engflow.mail;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetHeaders;
import org.eclipse.angus.mail.iap.Argument;
import org.eclipse.angus.mail.iap.ProtocolException;
import org.eclipse.angus.mail.iap.Response;
import org.eclipse.angus.mail.imap.protocol.BODY;
import org.eclipse.angus.mail.imap.protocol.FetchResponse;
import org.eclipse.angus.mail.imap.protocol.IMAPProtocol;
import org.eclipse.angus.mail.imap.protocol.IMAPResponse;
import org.eclipse.angus.mail.imap.protocol.UID;

/**
 * No Jakarta Mail client-side SEARCH fallback. Match the exact Message-ID using
 * only server-side SEARCH and batched header FETCH commands.
 */
final class SentCopyLookup {

    private static final int HEADER_LIMIT = 64;
    private static final int DATE_LIMIT = 512;
    private static final int BATCH = 100;
    private static final DateTimeFormatter IMAP_DATE = DateTimeFormatter.ofPattern("d-MMM-uuuu", Locale.ENGLISH);

    record Result(boolean found, String failure) {

        boolean confirmed() {
            return failure == null;
        }
    }

    record Query(boolean uid, long[] ids, String failure) {

        boolean confirmed() {
            return failure == null;
        }
    }

    private SentCopyLookup() {
    }

    static Result find(IMAPProtocol protocol, String id, Date sentDate, boolean dateFirst, BooleanSupplier expired)
            throws ProtocolException {
        if (id == null || id.isBlank()) {
            return new Result(false, "ID");
        }
        // Yandex's HEADER search is not reliably supported. Do not equate an
        // empty HEADER response with proof of absence on that provider.
        Result date = null;
        if (dateFirst) {
            date = dateSearch(protocol, id, sentDate, expired);
            if (date.confirmed()) {
                return date;
            }
        }
        Argument header = new Argument().writeAtom("HEADER").writeAtom("Message-ID").writeString(id).writeAtom("ALL");
        Result byUid = lookup(protocol, true, header, id, HEADER_LIMIT, expired);
        if (byUid.confirmed() && (byUid.found() || !dateFirst)) {
            return byUid;
        }
        Result bySequence = lookup(protocol, false, header, id, HEADER_LIMIT, expired);
        if (bySequence.confirmed() && (bySequence.found() || !dateFirst)) {
            return bySequence;
        }
        if (date == null) {
            date = dateSearch(protocol, id, sentDate, expired);
            if (date.confirmed()) {
                return date;
            }
        }
        return new Result(false, "D:" + code(date) + "/U:" + code(byUid) + "/H:" + code(bySequence));
    }

    private static String code(Result result) {
        return result.failure() == null ? "EMPTY" : result.failure();
    }

    static String cutoff(Date sentDate) {
        if (sentDate == null || sentDate.toInstant().isAfter(Instant.now().plusSeconds(172800))) {
            return null;
        }
        // SMTP receipt and the source MIME Date of an EngFlow APPEND both
        // precede the copy; search includes two extra calendar days for TZ.
        return LocalDate.ofInstant(sentDate.toInstant(), ZoneOffset.UTC).minusDays(2).format(IMAP_DATE);
    }

    private static Result dateSearch(IMAPProtocol protocol, String id, Date sentDate, BooleanSupplier expired) throws ProtocolException {
        String cutoff = cutoff(sentDate);
        if (cutoff == null) {
            return new Result(false, "DATE");
        }
        // Cover both the IMAP internal date and the unchanged source Date header,
        // including a copy moved with a preserved internal date.
        Argument both = new Argument().writeAtom("OR").writeAtom("SINCE").writeString(cutoff)
                .writeAtom("SENTSINCE").writeString(cutoff);
        Result uidBoth = lookup(protocol, true, both, id, DATE_LIMIT, expired);
        if (uidBoth.confirmed() || "LIMIT".equals(uidBoth.failure())) {
            return uidBoth;
        }
        Result sequenceBoth = lookup(protocol, false, both, id, DATE_LIMIT, expired);
        if (sequenceBoth.confirmed() || "LIMIT".equals(sequenceBoth.failure())) {
            return sequenceBoth;
        }
        if (code(uidBoth).startsWith("FETCH-") || code(sequenceBoth).startsWith("FETCH-")) {
            return new Result(false, "OR-" + code(uidBoth) + "-" + code(sequenceBoth));
        }
        // Some providers implement SINCE but not SENTSINCE/OR. An outgoing
        // server copy receives its internal date at submission; EngFlow APPEND
        // uses the original MIME Date. Neither falls before this cutoff.
        Argument since = new Argument().writeAtom("SINCE").writeString(cutoff);
        Result uidSince = lookup(protocol, true, since, id, DATE_LIMIT, expired);
        if (uidSince.confirmed() || "LIMIT".equals(uidSince.failure())) {
            return uidSince;
        }
        Result sequenceSince = lookup(protocol, false, since, id, DATE_LIMIT, expired);
        if (sequenceSince.confirmed()) {
            return sequenceSince;
        }
        return new Result(false, "OR-" + code(uidBoth) + "-" + code(sequenceBoth)
                + "/SINCE-" + code(uidSince) + "-" + code(sequenceSince));
    }

    private static Result lookup(IMAPProtocol protocol, boolean uid, Argument args, String id, int limit, BooleanSupplier expired)
            throws ProtocolException {
        ensureActive(expired);
        Query query = query(protocol, uid, args, limit);
        if (!query.confirmed()) {
            return new Result(false, query.failure());
        }
        return scan(protocol, query, id, expired);
    }

    static Query query(IMAPProtocol protocol, boolean uid, Argument args, int limit) throws ProtocolException {
        Response[] responses = protocol.command(uid ? "UID SEARCH" : "SEARCH", args);
        Response finalReply = finalReply(responses);
        List<Long> matches = new ArrayList<>();
        boolean sawSearch = false;
        boolean shifted = false;
        boolean malformed = false;
        if (finalReply.isOK()) {
            for (int i = 0; i < responses.length; i++) {
                if (responses[i] instanceof IMAPResponse entry) {
                    if (entry.keyEquals("SEARCH")) {
                        sawSearch = true;
                        StringTokenizer tokens = new StringTokenizer(entry.getRest());
                        while (tokens.hasMoreTokens()) {
                            try {
                                long value = Long.parseLong(tokens.nextToken());
                                if (value <= 0 || value > 4294967295L) {
                                    malformed = true;
                                } else if (matches.size() <= limit) {
                                    matches.add(value);
                                }
                            } catch (NumberFormatException ex) {
                                malformed = true;
                            }
                        }
                        responses[i] = null;
                    } else if (entry.keyEquals("EXPUNGE") || entry.keyEquals("VANISHED")) {
                        shifted = true;
                    }
                }
            }
        }
        String refusal = responseCode(protocol, responses, finalReply);
        if (refusal != null) {
            return new Query(uid, null, refusal);
        }
        if (!sawSearch || malformed || (!uid && shifted)) {
            return new Query(uid, null, "RESULT");
        }
        if (matches.size() > limit) {
            return new Query(uid, null, "LIMIT");
        }
        return new Query(uid, matches.stream().mapToLong(Long::longValue).distinct().toArray(), null);
    }

    private static Result scan(IMAPProtocol protocol, Query query, String id, BooleanSupplier expired) throws ProtocolException {
        for (int start = 0; start < query.ids().length; start += BATCH) {
            ensureActive(expired);
            long[] batch = Arrays.copyOfRange(query.ids(), start, Math.min(start + BATCH, query.ids().length));
            Result result = fetchBatch(protocol, query.uid(), batch, id);
            if (!result.confirmed() || result.found()) {
                return result;
            }
        }
        return new Result(false, null);
    }

    // UIDNEXT captured before SMTP excludes every older message. Numeric bounds
    // are intentional: UIDNEXT:* would include the last old UID when the range is
    // empty.
    static Result findRange(IMAPProtocol protocol, long first, long last, String id, BooleanSupplier expired) throws ProtocolException {
        ensureActive(expired);
        if (first < 1 || last < first || last > 4294967295L || last - first >= 10000) {
            return new Result(false, "RANGE");
        }
        Argument fields = new Argument().writeAtom("UID").writeAtom("BODY.PEEK[HEADER.FIELDS (MESSAGE-ID)]");
        Argument args = new Argument().writeAtom(first + ":" + last).writeArgument(fields);
        Response[] responses = protocol.command("UID FETCH", args);
        Response finalReply = finalReply(responses);
        boolean found = false;
        boolean incomplete = false;
        int scanned = 0;
        if (finalReply.isOK()) {
            for (Response response : responses) {
                if (response instanceof FetchResponse item) {
                    UID identifier = item.getItem(UID.class);
                    BODY header = item.getItem(BODY.class);
                    if (identifier == null && header == null) {
                        continue; // unsolicited flag update
                    }
                    if (identifier == null || identifier.uid < first || identifier.uid > last) {
                        // An old/out-of-range unsolicited response is not a copy.
                        if (identifier == null) {
                            incomplete = true;
                        }
                        continue;
                    }
                    if (++scanned > DATE_LIMIT || header == null || header.getByteArrayInputStream() == null
                            || header.getSection() == null
                            || !header.getSection().toUpperCase(Locale.ROOT).matches("HEADER\\.FIELDS\\s*\\(\\s*MESSAGE-ID\\s*\\)")) {
                        incomplete = true;
                        continue;
                    }
                    try {
                        var headers = new InternetHeaders(header.getByteArrayInputStream());
                        String[] ids = headers.getHeader("Message-ID");
                        found |= ids != null && Arrays.stream(ids).map(String::trim).anyMatch(id::equals);
                    } catch (MessagingException ex) {
                        incomplete = true;
                    }
                }
            }
        }
        String refusal = responseCode(protocol, responses, finalReply);
        if (refusal != null) {
            return new Result(false, "UID-FETCH-" + refusal);
        }
        if (incomplete) {
            return new Result(false, scanned > DATE_LIMIT ? "RANGE-LIMIT" : "UID-FETCH-RESULT");
        }
        return new Result(found, null);
    }

    private static Result fetchBatch(IMAPProtocol protocol, boolean uid, long[] batch, String id) throws ProtocolException {
        String range = Arrays.stream(batch).mapToObj(Long::toString).collect(Collectors.joining(","));
        Argument fields = new Argument().writeAtom("UID").writeAtom("BODY.PEEK[HEADER.FIELDS (MESSAGE-ID)]");
        Argument args = new Argument().writeAtom(range).writeArgument(fields);
        Response[] responses = protocol.command(uid ? "UID FETCH" : "FETCH", args);
        Response finalReply = finalReply(responses);
        Set<Long> needed = new HashSet<>();
        Arrays.stream(batch).boxed().forEach(needed::add);
        Set<Long> seen = new HashSet<>();
        boolean found = false;
        boolean shifted = false;
        if (finalReply.isOK()) {
            for (Response response : responses) {
                if (response instanceof IMAPResponse entry && (entry.keyEquals("EXPUNGE") || entry.keyEquals("VANISHED"))) {
                    shifted = true;
                }
                if (response instanceof FetchResponse item) {
                    UID identifier = item.getItem(UID.class);
                    BODY header = item.getItem(BODY.class);
                    if (identifier == null || header == null || header.getByteArrayInputStream() == null
                            || header.getSection() == null
                            || !header.getSection().toUpperCase(Locale.ROOT).matches("HEADER\\.FIELDS\\s*\\(\\s*MESSAGE-ID\\s*\\)")) {
                        continue;
                    }
                    long key = uid ? identifier.uid : item.getNumber();
                    if (needed.contains(key)) {
                        try {
                            var headers = new InternetHeaders(header.getByteArrayInputStream());
                            String[] ids = headers.getHeader("Message-ID");
                            found |= ids != null && Arrays.stream(ids).map(String::trim).anyMatch(id::equals);
                            seen.add(key);
                        } catch (MessagingException ex) {
                            // Malformed header is not evidence that a copy is absent.
                        }
                    }
                }
            }
        }
        String refusal = responseCode(protocol, responses, finalReply);
        if (refusal != null) {
            return new Result(false, "FETCH-" + refusal);
        }
        if ((!uid && shifted) || !seen.containsAll(needed)) {
            return new Result(false, "FETCH-RESULT");
        }
        return new Result(found, null);
    }

    private static Response finalReply(Response[] responses) throws ProtocolException {
        if (responses == null || responses.length == 0) {
            throw new ProtocolException("IMAP response missing");
        }
        return responses[responses.length - 1];
    }

    private static String responseCode(IMAPProtocol protocol, Response[] responses, Response reply) throws ProtocolException {
        protocol.notifyResponseHandlers(responses);
        if (reply.isNO()) {
            return "NO";
        }
        if (reply.isBAD()) {
            return "BAD";
        }
        protocol.handleResult(reply);
        return reply.isOK() && reply.isTagged() ? null : "STATUS";
    }

    private static void ensureActive(BooleanSupplier expired) throws ProtocolException {
        if (expired.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new ProtocolException("IMAP deadline");
        }
    }
}
