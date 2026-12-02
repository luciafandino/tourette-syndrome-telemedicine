package server.infrastructure.security;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Collections;

/**
 * Creates the TLS server socket of the hospital server.
 *
 * TLS (Transport Layer Security) encrypts everything that travels through the socket. During the handshake:
 *  1. The server sends its certificate, which contains its RSA public key.
 *  2. The server signs the handshake with its RSA private key, so the client knows it is the real server
 *     (only the owner of server-keystore.p12 can produce that signature).
 *  3. Both sides agree on a new secret key with ephemeral Diffie-Hellman (ECDHE). This key never travels
 *     through the network and is different for every connection (forward secrecy).
 *  4. From then on every message is encrypted and protected against changes with AES-GCM.
 *
 * The returned SSLServerSocket is still a ServerSocket: accept() returns an SSLSocket, which is still a Socket.
 * Because of that, the decorators of ClientHandler (InputStreamReader + BufferedReader, OutputStreamWriter +
 * BufferedWriter) and the JSON protocol work exactly as before; TLS works underneath them.
 *
 * Usage in HospitalServer.start():  serverSocket =TlsServerSocketFactory.create(portNumber);
 */
public final class TlsServerSocketFactory {

    /** The only TLS version we accept, the newest one (TLS 1.3, RFC 8446). */
    public static final String TLS_PROTOCOL = "TLSv1.3";

    /** Location of the server key file inside the server resources (server/src/main/resources/tls). */
    public static final String KEYSTORE_RESOURCE = "/tls/server-keystore.p12";

    /** System property that can replace the default password, for example: java -Dtictrack.keystore.password=... */
    public static final String PASSWORD_PROPERTY = "tictrack.keystore.password";

    /** Environment variable that can replace the default password. */
    public static final String PASSWORD_ENV = "TICTRACK_KEYSTORE_PASSWORD";

    // NOTE: a default password is needed so the project works "out of the box".
    // In a real hospital the password would come only from the property or the environment variable.
    private static final String DEFAULT_PASSWORD = "TicTrackTLS2026";

    // PKCS12 is the standard format for key files (the same format keytool creates by default)
    private static final String KEYSTORE_TYPE = "PKCS12";

    /**
     * Private constructor: this is a utility class with static methods only.
     */
    private TlsServerSocketFactory() {
    }

    /**
     * Creates a TLS 1.3 server socket on the given port, using the server key file of the resources.
     * @param port TCP port to listen on (0 asks the operating system for any free port, useful in tests)
     * @return a bound SSLServerSocket that only accepts TLS 1.3 connections
     * @throws TlsConfigurationException if the key file is missing, damaged, has no private key or the password is wrong
     * @throws IOException if the port cannot be opened (for example, another program already uses it)
     */
    public static SSLServerSocket create(int port) throws IOException {
        try (InputStream keystoreStream = TlsServerSocketFactory.class.getResourceAsStream(KEYSTORE_RESOURCE)) {
            if (keystoreStream == null) {
                throw new TlsConfigurationException("The server key file " + KEYSTORE_RESOURCE
                        + " was not found. Run tls/generate-tls-keys from the project root.");
            }
            return create(port, keystoreStream, resolvePassword());
        }
    }

    /**
     * Creates a TLS 1.3 server socket on the given port with a key file given by the caller (used by the tests).
     * @param port TCP port to listen on (0 = any free port)
     * @param keystoreStream content of a PKCS12 key file that contains the server private key and certificate
     * @param password password of the key file; the array is cleared after use
     * @return a bound SSLServerSocket that only accepts TLS 1.3 connections
     * @throws TlsConfigurationException if the key file cannot be used
     * @throws IOException if the port cannot be opened
     */
    public static SSLServerSocket create(int port, InputStream keystoreStream, char[] password) throws IOException {
        // Guard clause
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("The port must be between 0 and 65535");
        }

        SSLContext context = buildContext(keystoreStream, password);
        SSLServerSocketFactory factory = context.getServerSocketFactory();

        // createServerSocket() binds the port, like "new ServerSocket(port)" does
        SSLServerSocket serverSocket = (SSLServerSocket) factory.createServerSocket(port);
        try {
            serverSocket.setEnabledProtocols(new String[]{TLS_PROTOCOL}); // refuse TLS 1.2 and older versions
            serverSocket.setNeedClientAuth(false); // clients prove who they are with username and password, not with certificates
        } catch (IllegalArgumentException e) { // the Java installation does not support TLS 1.3
            serverSocket.close();
            throw new TlsConfigurationException("This Java installation does not support " + TLS_PROTOCOL, e);
        }
        return serverSocket;
    }

    /**
     * Loads the key file and builds the SSLContext that holds the server private key and certificate.
     * @param keystoreStream content of the PKCS12 key file
     * @param password password of the key file; the array is cleared after use
     * @return an SSLContext ready to create TLS server sockets
     * @throws TlsConfigurationException if the key file cannot be used
     */
    static SSLContext buildContext(InputStream keystoreStream, char[] password) throws TlsConfigurationException {
        // Guard clauses
        if (keystoreStream == null) {
            throw new TlsConfigurationException("No key file was given to the TLS server");
        }
        if (password == null) {
            throw new TlsConfigurationException("No password was given for the server key file");
        }

        try {
            // 1. Open the key file (a wrong password or a damaged file throws an IOException here)
            KeyStore keyStore = KeyStore.getInstance(KEYSTORE_TYPE);
            keyStore.load(keystoreStream, password);

            // 2. Check that the file really contains a private key (a truststore only has certificates)
            if (!containsPrivateKey(keyStore)) {
                throw new TlsConfigurationException("The server key file contains no private key. "
                        + "Did you use client-truststore.p12 instead of server-keystore.p12?");
            }

            // 3. The KeyManagerFactory gives the private key and the certificate to TLS
            KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagerFactory.init(keyStore, password);

            // 4. The SSLContext joins everything; no TrustManagers because the server does not check client
            //    certificates, and the default SecureRandom (null) is a strong random generator
            SSLContext context = SSLContext.getInstance(TLS_PROTOCOL);
            context.init(keyManagerFactory.getKeyManagers(), null, null);
            return context;

        } catch (TlsConfigurationException e) {
            throw e; // already has a clear message (it is an IOException, so it must be caught before the next block)
        } catch (IOException | GeneralSecurityException e) {
            throw new TlsConfigurationException(
                    "The server key file could not be opened: the password is wrong or the file is damaged", e);
        } finally {
            Arrays.fill(password, '\0'); // do not keep the password in memory longer than needed
        }
    }

    /**
     * @param keyStore an opened key file
     * @return true if at least one entry is a private key
     * @throws GeneralSecurityException if the key file cannot be read
     */
    private static boolean containsPrivateKey(KeyStore keyStore) throws GeneralSecurityException {
        for (String alias : Collections.list(keyStore.aliases())) {
            if (keyStore.isKeyEntry(alias)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Chooses the key file password: first the system property, then the environment variable, then the default.
     * @return the password as a char array (char[] can be cleared after use, a String cannot)
     */
    private static char[] resolvePassword() {
        String fromProperty = System.getProperty(PASSWORD_PROPERTY);
        if (fromProperty != null && !fromProperty.isBlank()) {
            return fromProperty.toCharArray();
        }
        String fromEnvironment = System.getenv(PASSWORD_ENV);
        if (fromEnvironment != null && !fromEnvironment.isBlank()) {
            return fromEnvironment.toCharArray();
        }
        return DEFAULT_PASSWORD.toCharArray();
    }
}