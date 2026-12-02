package server.infrastructure.protocol;

/**
 * This enum defines and categorizes the possible protocol errors detected by the server when it reads a request.
 * It is the server-side partner of PatientProtocolErrorTypes (patient application).
 */
public enum ServerProtocolErrorTypes {
    EMPTY_REQUEST("The request is empty"),
    NULL_REQUEST("The client request cannot be null"),
    MALFORMED_JSON("The received message is not valid JSON"),
    INVALID_COMMON_FIELD("Missing or invalid common request field"),
    UNEXPECTED_FIELD("Unexpected request field"),
    INVALID_REQUEST_TYPE("The type of a client message must be REQUEST"),
    UNEXPECTED_ACTION("Unexpected request action"),
    MISSING_DATA("The field data must be a JSON object"),
    INVALID_DATA_STRUCTURE("Invalid request data structure"),
    INVALID_INTEGER_FIELD("Missing or invalid integer field"),
    INVALID_STRING_FIELD("Missing or invalid string field"),
    INVALID_BOOLEAN_FIELD("Missing or invalid boolean field"),
    INVALID_FIELD_VALUE("Invalid request field value");

    private final String message;

    ServerProtocolErrorTypes(String message){
        this.message = message;
    }


    public String getMessage(){
        return message;
    }
}