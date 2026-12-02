package server.infrastructure.protocol;

import server.exceptions.TelemedicineException;

import java.util.Objects;

/**
 * This class represents an exception associated with a particular protocol error type.
 */
public class ServerProtocolException extends TelemedicineException {

    private static final long serialVersionUID = 1L;
    private final ServerProtocolErrorTypes errorType;

    public ServerProtocolException(ServerProtocolErrorTypes errorType) {
        super(errorType.getMessage());
        this.errorType = errorType;
    }

    public ServerProtocolException(ServerProtocolErrorTypes errorType, String message) {
        super(message);
        this.errorType = Objects.requireNonNull(errorType);
    }

    public ServerProtocolException(ServerProtocolErrorTypes errorType, Throwable cause) {
        super(errorType.getMessage(), cause); // getMessage() already rejects a null error type
        this.errorType = Objects.requireNonNull(errorType);
    }


    public ServerProtocolErrorTypes getErrorType() {
        return errorType;
    }
}
