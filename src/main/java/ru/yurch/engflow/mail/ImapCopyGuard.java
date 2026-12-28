package ru.yurch.engflow.mail;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLSocketFactory;
import jakarta.mail.Session;

/**
 * Tracks the underlying TCP socket, not just its TLS wrapper. Closing it aborts
 * the blocking IMAP read even when the mail library holds monitors. The
 * original SSL factory and Jakarta Mail's hostname verification remain in use.
 */
final class ImapCopyGuard {

    private final AtomicBoolean expired = new AtomicBoolean();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();

    boolean expired() {
        return expired.get();
    }

    void configure(Session session) {
        Object configured = session.getProperties().get("mail.imap.ssl.socketFactory");
        SSLSocketFactory delegate = configured instanceof SSLSocketFactory factory
                ? factory
                : (SSLSocketFactory) SSLSocketFactory.getDefault();
        session.getProperties().put("mail.imap.ssl.socketFactory", new TrackingFactory(delegate));
        session.getProperties().setProperty("mail.imap.socketFactory.fallback", "false");
    }

    void expire() {
        expired.set(true);
    }

    void closeSockets() {
        for (Socket socket : sockets) {
            close(socket);
        }
    }

    private Socket track(Socket socket) throws IOException {
        sockets.add(socket);
        if (expired()) {
            close(socket);
            throw new IOException("IMAP operation deadline");
        }
        return socket;
    }

    private static void close(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // The operation is already unconfirmed.
        }
    }

    private final class TrackingFactory extends SSLSocketFactory {

        private final SSLSocketFactory delegate;

        private TrackingFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        @Override
        public Socket createSocket(Socket socket, String host, int port, boolean autoClose) throws IOException {
            // Register raw TCP before the TLS layer is created/handshakes.
            track(socket);
            return delegate.createSocket(socket, host, port, autoClose);
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() throws IOException {
            return track(delegate.createSocket());
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return track(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
            return track(delegate.createSocket(host, port, local, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return track(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException {
            return track(delegate.createSocket(host, port, local, localPort));
        }
    }
}
