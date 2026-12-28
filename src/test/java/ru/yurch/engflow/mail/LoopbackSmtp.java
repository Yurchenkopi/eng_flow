package ru.yurch.engflow.mail;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntPredicate;
import javax.net.ServerSocketFactory;

/**
 * One local connection: negative RCPT response or loss of the final DATA
 * acknowledgement.
 */
final class LoopbackSmtp implements AutoCloseable {

    private final ServerSocket server;
    private final Thread worker;
    private final AtomicInteger bodies = new AtomicInteger();
    private final AtomicInteger auths = new AtomicInteger();

    LoopbackSmtp(ServerSocketFactory sockets, boolean reject) throws IOException {
        this(sockets, ignored -> reject);
    }

    LoopbackSmtp(ServerSocketFactory sockets, IntPredicate reject) throws IOException {
        server = sockets.createServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(8000);
        worker = Thread.ofVirtual().start(() -> serve(reject));
    }

    int port() {
        return server.getLocalPort();
    }

    int bodies() {
        return bodies.get();
    }

    int auths() {
        return auths.get();
    }

    private void serve(IntPredicate reject) {
        try (Socket socket = server.accept();
                BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII))) {
            socket.setSoTimeout(8000);
            reply(out, "220 test ESMTP");
            String line;
            int recipientCount = 0;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("EHLO")) {
                    reply(out, "250-test");
                    reply(out, "250 AUTH PLAIN");
                } else if (line.startsWith("AUTH")) {
                    auths.incrementAndGet();
                    reply(out, "235 OK");
                } else if (line.startsWith("RCPT")) {
                    reply(out, reject.test(++recipientCount) ? "550 recipient rejected" : "250 OK");
                } else if (line.equals("DATA")) {
                    reply(out, "354 send");
                    while ((line = in.readLine()) != null && !line.equals(".")) {
                        // Consume this synthetic message without recording its content.
                    }
                    bodies.incrementAndGet();
                    return;
                } else if (line.equals("QUIT")) {
                    reply(out, "221 bye");
                    return;
                } else {
                    reply(out, "250 OK");
                }
            }
        } catch (IOException ignored) {
            // Expected on failed TLS or when the client closes without a final reply.
        }
    }

    private static void reply(BufferedWriter output, String response) throws IOException {
        output.write(response);
        output.write("\r\n");
        output.flush();
    }

    @Override
    public void close() throws Exception {
        server.close();
        worker.join(9000);
    }
}
