package server.infrastructure.security;

import java.io.IOException;

/**
 * Thrown when the TLS key file of the server cannot be used: the file is missing, the password is wrong,
 * the file is damaged or it does not contain a private key.
 *
 * NOTE: it extends IOException on purpose. HospitalServer.start() already declares "throws IOException",
 * so replacing "new ServerSocket(port)" with "TlsServerSocketFactory.create(port)" does not force any other
 * method signature to change. Code that wants to show a specific message can still catch this class first.
 */
public class TlsConfigurationException extends IOException {

    private static final long serialVersionUID = 1L;

    /**
     * @param message clear explanation of what is wrong with the key file
     */
    public TlsConfigurationException(String message) {
        super(message);
    }

    /**
     * @param message clear explanation of what is wrong with the key file
     * @param cause the original exception thrown by the Java security classes
     */
    public TlsConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
