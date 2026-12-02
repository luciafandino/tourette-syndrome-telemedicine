package server.service.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import server.infrastructure.security.TlsConfigurationException;
import server.infrastructure.security.TlsServerSocketFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for TlsServerSocketFactory: the server side of the encrypted connection.
 * Every test uses port 0 (the operating system chooses a free port), so it never collides with port 9000
 * of PatientServerConnectionTest or with a server that is already running.
 * The client side is built here with the standard Java classes and the test copy of client-truststore.p12.
 */
class TlsServerSocketFactoryTest {

    private static final String PASSWORD = "TicTrackTLS2026";
    private static final String TRUSTSTORE_RESOURCE = "/tls/client-truststore.p12";
    private static final int TIMEOUT_MS = 5000;

    private SSLServerSocket serverSocket;

    @AfterEach
    void closeServer() throws IOException {
        if (serverSocket != null) {
            serverSocket.close();
        }
    }

    @Test
    void createsServerSocketThatOnlyAcceptsTls13() throws IOException {
        serverSocket = TlsServerSocketFactory.create(0);

        assertTrue(serverSocket.getLocalPort() > 0, "The server socket must be bound to a port");
        assertEquals(1, serverSocket.getEnabledProtocols().length);
        assertEquals("TLSv1.3", serverSocket.getEnabledProtocols()[0]);
        assertFalse(serverSocket.getNeedClientAuth(), "Clients log in with a password, not with certificates");
    }

    @Test
    void trustedClientExchangesJsonLineOverTls13() throws Exception {
        serverSocket = TlsServerSocketFactory.create(0);
        Thread server = startEchoServer(serverSocket, new AtomicReference<>());

        // The accent checks that UTF-8 still works through the encrypted stream
        String request = "{\"type\":\"REQUEST\",\"action\":\"LOGIN\",\"data\":{\"username\":\"lucía\",\"password\":\"Tics2026!\"}}";

        try (SSLSocket client = trustedClient(serverSocket.getLocalPort())) {
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            writer.write(request);
            writer.write('\n');
            writer.flush();

            assertEquals(request, reader.readLine(), "The JSON line must arrive unchanged through TLS");
            assertEquals("TLSv1.3", client.getSession().getProtocol());
            assertTrue(client.getSession().getCipherSuite().startsWith("TLS_AES"),
                    "TLS 1.3 encrypts with AES-GCM, but the suite was " + client.getSession().getCipherSuite());
        }
        server.join(TIMEOUT_MS);
    }

    @Test
    void clientThatDoesNotTrustOurCertificateIsRejected() throws Exception {
        serverSocket = TlsServerSocketFactory.create(0);
        Thread server = startEchoServer(serverSocket, new AtomicReference<>());

        // This client trusts only the normal Java certificate authorities, not our self-signed certificate
        SSLContext defaultContext = SSLContext.getInstance("TLSv1.3");
        defaultContext.init(null, null, null);

        try (SSLSocket client = (SSLSocket) defaultContext.getSocketFactory().createSocket("localhost", serverSocket.getLocalPort())) {
            client.setSoTimeout(TIMEOUT_MS);
            assertThrows(SSLHandshakeException.class, client::startHandshake);
        }
        server.join(TIMEOUT_MS);
    }

    @Test
    void plainTcpClientCannotTalkToTheServer() throws Exception {
        serverSocket = TlsServerSocketFactory.create(0);
        AtomicReference<Exception> serverError = new AtomicReference<>();
        Thread server = startEchoServer(serverSocket, serverError);

        // An old client without TLS sends readable JSON: the server must refuse it instead of reading it
        try (Socket plainClient = new Socket("localhost", serverSocket.getLocalPort())) {
            plainClient.setSoTimeout(TIMEOUT_MS);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(plainClient.getOutputStream(), StandardCharsets.UTF_8));
            writer.write("{\"type\":\"REQUEST\",\"action\":\"LOGIN\",\"data\":{}}\n");
            writer.flush();
        }
        server.join(TIMEOUT_MS);

        assertInstanceOf(SSLException.class, serverError.get(), "The server must reject data that is not TLS");
    }

    @Test
    void wrongPasswordGivesClearError() throws IOException {
        try (InputStream keystore = getClass().getResourceAsStream("/tls/server-keystore.p12")) {
            TlsConfigurationException e = assertThrows(TlsConfigurationException.class,
                    () -> TlsServerSocketFactory.create(0, keystore, "wrong-password".toCharArray()));
            assertTrue(e.getMessage().contains("password"));
        }
    }

    @Test
    void fileWithoutPrivateKeyIsRefused() throws IOException {
        // The client truststore only has the certificate, so a server cannot use it
        try (InputStream truststore = getClass().getResourceAsStream(TRUSTSTORE_RESOURCE)) {
            TlsConfigurationException e = assertThrows(TlsConfigurationException.class,
                    () -> TlsServerSocketFactory.create(0, truststore, PASSWORD.toCharArray()));
            assertTrue(e.getMessage().contains("no private key"));
        }
    }

    @Test
    void missingKeyFileGivesClearError() {
        assertThrows(TlsConfigurationException.class,
                () -> TlsServerSocketFactory.create(0, null, PASSWORD.toCharArray()));
    }

    @Test
    void invalidPortIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> TlsServerSocketFactory.create(70000));
    }

    // Helpers

    /**
     * Starts a thread that accepts ONE client, reads one line and sends the same line back.
     * @param socket TLS server socket to accept on
     * @param error where the thread saves the exception if the client cannot be read
     * @return the started thread
     */
    private Thread startEchoServer(SSLServerSocket socket, AtomicReference<Exception> error) {
        Thread thread = new Thread(() -> {
            try (Socket client = socket.accept()) {
                client.setSoTimeout(TIMEOUT_MS);
                BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8));
                String line = reader.readLine(); // the TLS handshake happens here, in the client's thread
                if (line != null) {
                    writer.write(line);
                    writer.write('\n');
                    writer.flush();
                }
            } catch (Exception e) {
                error.set(e);
            }
        });
        thread.start();
        return thread;
    }

    /**
     * Builds a client that trusts only the TicTrack certificate (test copy of client-truststore.p12).
     * @param port port of the test server
     * @return a connected SSLSocket after the handshake
     */
    private SSLSocket trustedClient(int port) throws Exception {
        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = getClass().getResourceAsStream(TRUSTSTORE_RESOURCE)) {
            assertNotNull(in, "Missing test resource " + TRUSTSTORE_RESOURCE);
            trustStore.load(in, PASSWORD.toCharArray());
        }
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init(trustStore);
        SSLContext context = SSLContext.getInstance("TLSv1.3");
        context.init(null, trustManagerFactory.getTrustManagers(), null);

        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket("localhost", port);
        socket.setSoTimeout(TIMEOUT_MS);
        socket.startHandshake();
        return socket;
    }
}
