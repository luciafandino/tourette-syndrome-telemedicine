package server.infrastructure.protocol;

import server.exceptions.TelemedicineException;

/**
 * Thrown by ServerProtocol when a message received from a client does not follow the TicTrack protocol:
 * it is not valid JSON, a common field (type, action, data) is missing or wrong, the action is unknown,
 * or a field inside "data" is missing, has the wrong type or is out of its allowed range.
 * <p>
 * The ServerController catches it and answers the client with status "ERROR" and this message in "info".
 * In this way one bad message never stops the server and never closes the connection of the client.
 * It is the server-side partner of PatientProtocolException in the patient application.
 */
public class ServerProtocolException extends TelemedicineException {

    private static final long serialVersionUID = 1L;

    /**
     * @param message what is wrong with the received message, for example: "The field ticSeverityLevel must be between 1 and 5"
     */
    public ServerProtocolException(String message) {
        super(message);
    }

    /**
     * @param message what is wrong with the received message
     * @param cause   original exception, for example the JsonSyntaxException thrown by Gson
     */
    public ServerProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
