package ru.yurch.engflow.mail;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.HeaderTerm;
import org.eclipse.angus.mail.iap.Argument;
import org.eclipse.angus.mail.iap.Response;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.protocol.IMAPProtocol;
import org.eclipse.angus.mail.imap.protocol.IMAPResponse;
import org.junit.jupiter.api.Test;

class SentCopiesTest {

    @Test
    void requestsSpecialUseExplicitlyWhenOrdinaryListDoesNotAdvertiseIt() throws Exception {
        IMAPProtocol server = mock(IMAPProtocol.class);
        Response[] response = {
                new IMAPResponse("* LIST (\\Drafts) \"/\" \"Drafts\""),
                new IMAPResponse("* LIST (\\Sent) \"/\" \"Outbox-copy\""),
                new IMAPResponse("A1 OK LIST completed")
        };
        when(server.command("LIST (SPECIAL-USE) \"\" \"*\"", null)).thenReturn(response);
        assertEquals("Outbox-copy", SentCopies.specialName(server));
    }

    @Test
    void serverSearchUsesStableUidsAndRejectsAnUnconfirmedResponse() throws Exception {
        IMAPProtocol server = mock(IMAPProtocol.class);
        Response[] response = {
                new IMAPResponse("* SEARCH 3 4294967294"),
                new IMAPResponse("A1 OK SEARCH completed")
        };
        when(server.command(org.mockito.ArgumentMatchers.eq("UID SEARCH"), any(Argument.class))).thenReturn(response);
        Argument args = new Argument().writeAtom("ALL");
        assertArrayEquals(new long[]{3, 4294967294L}, SentCopyLookup.query(server, true, args, 64).ids());
        when(server.command(org.mockito.ArgumentMatchers.eq("UID SEARCH"), any(Argument.class)))
                .thenReturn(new Response[]{new IMAPResponse("A2 NO SEARCH not supported")});
        assertEquals("NO", SentCopyLookup.query(server, true, args, 64).failure());
        when(server.command(org.mockito.ArgumentMatchers.eq("UID SEARCH"), any(Argument.class)))
                .thenReturn(new Response[]{new IMAPResponse("A3 OK missing untagged result")});
        assertEquals("RESULT", SentCopyLookup.query(server, true, args, 64).failure());
        when(server.command(org.mockito.ArgumentMatchers.eq("UID SEARCH"), any(Argument.class)))
                .thenReturn(new Response[]{new IMAPResponse("* SEARCH"), new IMAPResponse("A4 OK empty search")});
        assertArrayEquals(new long[0], SentCopyLookup.query(server, true, args, 64).ids());
        when(server.command(org.mockito.ArgumentMatchers.eq("UID SEARCH"), any(Argument.class)))
                .thenReturn(new Response[]{new IMAPResponse("* SEARCH 1 2 3"), new IMAPResponse("A5 OK search")});
        assertEquals("LIMIT", SentCopyLookup.query(server, true, args, 2).failure());
        when(server.command(org.mockito.ArgumentMatchers.eq("UID SEARCH"), any(Argument.class)))
                .thenReturn(new Response[]{new IMAPResponse("* SEARCH 1 invalid 2"), new IMAPResponse("A6 OK search")});
        assertEquals("RESULT", SentCopyLookup.query(server, true, args, 64).failure());
    }

    @Test
    void expiredCopyCannotAppendAfterSearchReturns() throws Exception {
        Store store = mock(Store.class);
        Folder sent = manual(store);
        AtomicBoolean expired = new AtomicBoolean();
        when(sent.search(any(HeaderTerm.class))).thenAnswer(call -> {
            expired.set(true);
            return new Message[0];
        });
        assertThrows(MessagingException.class, () -> SentCopies.save(store, "fixture", message(), new long[0], expired::get));
        verify(sent, never()).appendMessages(any(Message[].class));
    }

    @Test
    void discoversSpecialUseFolderInsteadOfAssumingAnEnglishName() throws Exception {
        Store store = mock(Store.class);
        Folder root = mock(Folder.class);
        IMAPFolder ordinary = mock(IMAPFolder.class);
        IMAPFolder sent = mock(IMAPFolder.class);
        when(store.getDefaultFolder()).thenReturn(root);
        when(root.list("*")).thenReturn(new Folder[]{ordinary, sent});
        when(ordinary.getAttributes()).thenReturn(new String[]{"\\Drafts"});
        when(sent.getAttributes()).thenReturn(new String[]{"\\sent"});
        when(sent.getType()).thenReturn(Folder.HOLDS_MESSAGES);
        assertSame(sent, SentCopies.folder(store, ""));
        verify(sent, never()).open(Folder.READ_ONLY);
    }

    @Test
    void acceptsDelayedServerCopyButNotSubstringHeaderMatch() throws Exception {
        Store store = mock(Store.class);
        Folder sent = manual(store);
        MimeMessage source = message();
        MimeMessage different = message();
        different.setHeader("Message-ID", "<different" + source.getMessageID());
        when(sent.search(any(HeaderTerm.class))).thenReturn(new Message[]{different}, new Message[]{source});
        SentCopies.save(store, "fixture", source, new long[]{1, 1});
        verify(sent, times(2)).search(any(HeaderTerm.class));
        verify(sent, never()).appendMessages(any(Message[].class));
        verify(sent).close(false);
    }

    @Test
    void lostAppendReplyLeadsToExactIdLookupAndNeverASecondAppend() throws Exception {
        Store store = mock(Store.class);
        Folder sent = manual(store);
        MimeMessage source = message();
        AtomicBoolean persisted = new AtomicBoolean();
        when(sent.search(any(HeaderTerm.class))).thenAnswer(call -> persisted.get() ? new Message[]{source} : new Message[0]);
        doAnswer(call -> {
            persisted.set(true);
            throw new MessagingException("Synthetic missing final APPEND reply");
        }).when(sent).appendMessages(any(Message[].class));
        assertThrows(MessagingException.class, () -> SentCopies.save(store, "fixture", source, new long[0]));
        SentCopies.save(store, "fixture", source, new long[0]);
        verify(sent).appendMessages(any(Message[].class));
        verify(sent, times(2)).close(false);
    }

    @Test
    void snapshotArraysAreDefensiveAndMimeRejectsMultipleRecipients() {
        var settings = new MailAccountService.Settings(1, "local", "Иван", "a@example.test", "a",
                "localhost", 465, "TLS", "localhost", 993, "TLS", true, "");
        MailTransport transport = new MailTransport();
        assertThrows(IllegalArgumentException.class, () -> transport.prepare(settings,
                new MailTransport.Envelope("one@example.test,two@example.test", "", "Subject", "plain", "html", null)));
        assertThrows(IllegalArgumentException.class, () -> transport.prepare(settings,
                new MailTransport.Envelope("one@example.test", "", "Subject\r\nBcc: other@example.test", "plain", "html", null)));
        byte[] source = {1, 2, 3};
        var prepared = new MailTransport.Prepared("id", source);
        source[0] = 4;
        assertNotSame(source, prepared.mime());
        assertEquals(1, prepared.mime()[0]);
    }

    private static Folder manual(Store store) throws MessagingException {
        Folder sent = mock(Folder.class);
        when(store.getFolder("fixture")).thenReturn(sent);
        when(sent.exists()).thenReturn(true);
        when(sent.getType()).thenReturn(Folder.HOLDS_MESSAGES);
        return sent;
    }

    private static MimeMessage message() throws MessagingException {
        var message = new MimeMessage(Session.getInstance(new Properties()));
        message.setText("test");
        message.saveChanges();
        return message;
    }
}
