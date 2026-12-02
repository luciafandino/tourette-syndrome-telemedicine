package patient.infrastructure.protocol;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import patient.model.*;
import patient.model.enums.AccountStatus;
import patient.model.enums.MonitoringState;
import patient.infrastructure.bitalino.Frame;
import patient.model.enums.SignalMeasured;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Defines the patient-side application communication protocol.
 * This class is responsible for converting outgoing requests into JSON and for processing incoming JSON responses
 * from the server.
 */
public class PatientProtocol {
    private final Gson gson;

    // Message types
    public static final String REQUEST = "REQUEST";
    public static final String RESPONSE = "RESPONSE";

    // Request actions
    public static final String USER_REGISTRATION = "USER_REGISTRATION";
    public static final String CLIENT_REGISTRATION = "CLIENT_REGISTRATION";
    public static final String LOGIN = "LOGIN";
    public static final String SUBMIT_SIGNS_AND_SYMPTOMS = "SUBMIT_SIGNS_AND_SYMPTOMS";
    public static final String SUBMIT_MONITORING = "SUBMIT_MONITORING";
    public static final String SUBMIT_MONITORING_SESSION = "SUBMIT_MONITORING_SESSION";
    public static final String GET_MONITORING_SESSIONS = "GET_MONITORING_SESSIONS";
    public static final String GET_DOCTORS = "GET_DOCTORS";
    public static final String CHOOSE_DOCTOR = "CHOOSE_DOCTOR";
    public static final String UPDATE_PATIENT_INFO = "UPDATE_PATIENT_INFO";
    public static final String GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES = "GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES";

    // Response statuses from the server
    public static final String OK = "OK";
    public static final String ERROR = "ERROR";
    public static final int SUCCESSFUL_SUBMISSION = -1;

    // Monitoring submission configuration: N_frames = sampling_frequency * time_seconds
    private static final int SAMPLING_FREQUENCY = 100;
    private static final int MONITORING_DURATION_SECONDS = 10*60; // 600
    private static final int TOTAL_FRAMES = SAMPLING_FREQUENCY * MONITORING_DURATION_SECONDS; //60000;
    private static final int FRAMES_PER_BLOCK = 1000;
    private static final int TOTAL_BLOCKS = TOTAL_FRAMES/FRAMES_PER_BLOCK;

    /*
    * NOTES:
    * A JSON response containing ERROR is not a communication exception, it is a response from the server that
    * PatientProtocol interprets.
    * We followed this logic: one serialization method per request action and one deserialization method per response action.
    * All toJson() methods return String, representing the JSON message sent to the server.
    * All fromJson() methods return the actual information needed: Patient, int, boolean, List<...>.
    * Server errors are handled consistently: methods returning objects or IDs throw an exception when the server returns "ERROR";
    * */

    /*
    * SUPER IMPORTANT EXPLANATION!!!!
    * toJson() methods rely on our parametrized constructors for internal validation of the objects via guard clauses.
    * HOWEVER, fromJson() methods do NOT call our parametrized constructor when reconstructing the object. Therefore, if
    * the server sends a corrupted JSON missing a required field, Gson will silently give us an object with invalid attributes
    * without throwing any exception, this is because Gson bypasses our constructors!
    * To prevent this, we need to explicitly check the returned fields from the JSON.
    *  */

    /// Gson: provides methods for converting Java objects to JSON and JSON to Java objects
    /// JsonElement: the general representation of any JSON value. Allows our helper methods in this class to accept different
    ///types of request data. Thus applying polymorphism.
    /// JsonObject: a JSON object containing key-value pairs. It represents the patient's structured requests and server's responses

    // THE SERVER MUST USE THE SAME ACTION NAMES AND FIELD NAMES -> WHICH IS OUR JSON "CONTRACT"

    /**
     * Constructor that initializes Gson with support for LocalDate and LocalDateTime though custom TypeAdapters.
     * Since Gson does not provide built-in serialization support for LocalDateTime.
     */
    public PatientProtocol() {
        GsonBuilder gsonBuilder = new GsonBuilder();
        // Register the LocalDateTime adapter
        gsonBuilder.registerTypeAdapter(LocalDateTime.class, new TypeAdapter<LocalDateTime>() { // <-- Opening brace starts a hidden subclass!
            @Override
            public void write(JsonWriter out, LocalDateTime value) throws IOException {
                out.value(value.toString());
            }

            @Override
            public LocalDateTime read(JsonReader in) throws IOException {
                return LocalDateTime.parse(in.nextString());
            }
        }.nullSafe());

        // Register the LocalDate adapter
        gsonBuilder.registerTypeAdapter(LocalDate.class, new TypeAdapter<LocalDate>() {
            @Override
            public void write(JsonWriter out, LocalDate value) throws IOException{
                out.value(value.toString());
            }
            @Override
            public LocalDate read(JsonReader in) throws IOException {
                return LocalDate.parse(in.nextString());
            }
        }.nullSafe());

        // Create the Gson with both registered type adapters
        this.gson = gsonBuilder.create();
    }

    /**
     * Converts to JSON the user's account registration credentials.
     * @param user object of User that is registering.
     * @return the JSON-format login request ready to be sent to the server
     */
    public String toJsonUserRegistration(User user){
        // Guard clauses
        // NOTE: we don't perform any validations of the User internal attributes, since that is the responsibility of
        //the corresponding constructor
        Objects.requireNonNull(user, "The user cannot be null");
        if(user.getUserID() != null){
            throw new IllegalArgumentException("The user already has an assigned ID");
        }
        // Create the data element
        JsonElement data = gson.toJsonTree(user);

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(USER_REGISTRATION, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the User object returned by the server.
     * @param json JSON-format string containing the user's ID received from the server
     * @return the parsed ID of the user
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    public int fromJsonUserRegistration(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, USER_REGISTRATION);

        // Interpret the response status
        String status = response.get("status").getAsString();
        if(ERROR.equals(status)){
            String info = "Unknown server error";
            if(response.has("info")){
                info = response.get("info").getAsString();
            }
            throw new IllegalStateException(info); // we notify the patient of an error
        }

        // Validate that the structure of the "data" field is a JsonObject
        if(!response.get("data").isJsonObject()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                    "The response data must be a JSON object");
        }

        // Extract the data from the successful response
        JsonObject data = response.get("data").getAsJsonObject();

        // Validate the received ID
        validateIntegerFieldWithinDataField(data, "userID", 1, Integer.MAX_VALUE);

        // Extract the ID
        int userID = data.get("userID").getAsBigDecimal().intValueExact();
        return userID;
    }

    /**
     * Converts to JSON the patient's account registration credentials.
     * @param patient object of Patient that is registering.
     * @return the JSON-format login request ready to be sent to the server.
     */
    public String toJsonClientRegistration(Patient patient){
        // Guard clause. NOTE: we don't introduce any additional guard clauses since our Patient constructor guarantees
        //the integrity of its attributes
        Objects.requireNonNull(patient, "The patient cannot be null");

        // Create the data element
        JsonElement data = gson.toJsonTree(patient);

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(CLIENT_REGISTRATION, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the User object returned by the server.
     * @param json JSON-format string containing the client's ID received from the server
     * @return true if the request was successful or false otherwise
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    public boolean fromJsonClientRegistration(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, CLIENT_REGISTRATION);

        // Interpret the response status
        String status = response.get("status").getAsString();
        boolean isASuccessfulResponse = OK.equals(status);
        return isASuccessfulResponse;
    }



    /**
     * Converts to JSON the patient's login credentials.
     * @param username patient's username
     * @param password patient's password
     * @return the JSON-format login request ready to be sent to the server
     */
    public String toJsonLogin(String username, String password){
        // Guard clause. NOTE: in this case we have to maintain these sanity checks because this method receives two strings
        //rather than an object whose constructor has already validated its attributes
        if(username == null || username.isBlank() || password == null || password.isBlank()){
            throw new IllegalArgumentException("Username and password are required");
        }

        // Create the data object
        JsonObject data = new JsonObject();
        data.addProperty("username", username);
        data.addProperty("password", password);

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(LOGIN, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the patient object returned by the server.
     * @param json JSON-format string containing the patient received from the server
     * @return the parsed patient object
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    public Patient fromJsonLogin(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, LOGIN);

        // Interpret the response status
        String status = response.get("status").getAsString();
        if(ERROR.equals(status)){
            String info = "Unknown server error";

            if(response.has("info")){
                info = response.get("info").getAsString();
            }
            throw new IllegalStateException(info); // we notify the patient about an error
        }

        // Validate that the structure of the "data" field is a JsonObject
        if(!response.get("data").isJsonObject()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                    "The data field must contain a JSON object");
        }
        // Extract the data from the successful response
        JsonObject data = response.get("data").getAsJsonObject();

        // Validate the JSON representation of a Patient int attributes (represented as Number in JSON)
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        validateIntegerFieldWithinDataField(data, "assignedDoctorID", -1, Integer.MAX_VALUE); // -1 is
        //a valid assigned doctor ID since it represents the case in which no doctor has been assigned to the patient yet
        if(data.get("assignedDoctorID").getAsInt() == 0){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_FIELD_VALUE,
                    "The assigned doctor ID must be -1 if no doctor has been assigned yet, or a positive integer otherwise");
        }

        // Validate JSON representation of a Patient object-type attributes (represented as String in JSON)
        validateStringFieldWithinDataField(data, "name");
        validateStringFieldWithinDataField(data, "surname");
        validateStringFieldWithinDataField(data, "email");
        validateStringFieldWithinDataField(data, "phoneNumber");
        validateStringFieldWithinDataField(data, "dateOfBirth");
        validateStringFieldWithinDataField(data, "gender");

        // Validate the monitoring session list
        if(!data.has("monitoringSessionList") || !data.get("monitoringSessionList").isJsonArray()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                    "The monitoring session list must be a JSON array");
        }

        // Convert the JSON data into a Patient object
        Patient parsedPatient;
        try{
            parsedPatient = gson.fromJson(data, Patient.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE, e);
        }

        return parsedPatient;
    }

    /**
     * Converts to JSON the patient's signs and symptoms questionnaire
     * @param signsAndSymptomsQuestionnaire object to serialize
     * @return the JSON-format of the patient's signs and symptoms questionnaire
     */
    public String toJsonSignsAndSymptoms(SignsAndSymptoms signsAndSymptomsQuestionnaire){
        // Guard clauses
        Objects.requireNonNull(signsAndSymptomsQuestionnaire, "The questionnaire cannot be null");
        if(signsAndSymptomsQuestionnaire.getSignsAndSymptomsID() != null){
            throw new IllegalArgumentException("The questionnaire already has an assigned ID");
        }
        // Create the data element
        JsonElement data = gson.toJsonTree(signsAndSymptomsQuestionnaire);

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(SUBMIT_SIGNS_AND_SYMPTOMS, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the ID generated by the database after successfully storing the patient's signs and symptoms.
     * @param json JSON-format string containing the server's response
     * @return the parsed signs and symptoms ID assigned by the database
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     * @throws IllegalStateException if the server returns ERROR
     */
    public int fromJsonSignsAndSymptoms(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }


        // Validate the common response fields
        validateFromJsonResponse(response, SUBMIT_SIGNS_AND_SYMPTOMS);

        // Interpret the response status
        String status = response.get("status").getAsString();
        if(ERROR.equals(status)){
            String info = "Unknown server error";
            if(response.has("info")){
                info = response.get("info").getAsString();
            }
            throw new IllegalStateException(info);
        }

        // Validate that the structure of the "data" field is a JsonObject
        if(!response.get("data").isJsonObject()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                    "The data field must contain a JSON object");
        }

        // Extract the data from the successful response
        JsonObject data = response.get("data").getAsJsonObject();

        // Validate the received ID
        validateIntegerFieldWithinDataField(data, "signsAndSymptomsID", 1, Integer.MAX_VALUE);

        // Extract the ID
        int signsAndSymptomsID = data.get("signsAndSymptomsID").getAsBigDecimal().intValueExact();
        return signsAndSymptomsID;
    }

    /**
     * Converts to JSON the recorded physiological signal frames into multiple JSON requests belonging to the same monitoring session.
     * @param monitoringSessionID ID assigned by the database
     * @param samplingFrequency acquisition frequency in Hz
     * @param channelsToAcquire acquired physiological channels
     * @param recordedFrames complete list of recorded frames
     * @return the JSON-format list of monitoring requests
     */
    public List<String> toJsonMonitoring(int monitoringSessionID, int samplingFrequency, int[] channelsToAcquire,
                                         List<Frame> recordedFrames){
        // Guard clauses
        Objects.requireNonNull(channelsToAcquire, "The channels cannot be null");
        Objects.requireNonNull(recordedFrames, "The recorded frames cannot be null");
        if(monitoringSessionID <= 0){ // Technically, this could never happen since the ID is automatically assigned by the database
            //However, we include this sanity check as it is a good practice if we decide to change our DB provider in the future
            throw new IllegalArgumentException("The monitoring session ID must be positive");
        }
        if(samplingFrequency != SAMPLING_FREQUENCY){
            throw new IllegalArgumentException("The sampling frequency must be " + SAMPLING_FREQUENCY + " Hz");
        }
        if(channelsToAcquire.length == 0 || channelsToAcquire.length > 2){
            throw new IllegalArgumentException("One or two channels must be selected");
        }

        for(int channel : channelsToAcquire){
            if(channel != 0 && channel != 1){
                throw new IllegalArgumentException("Only EMG and ECG channels are supported");
            }
        }
        if(channelsToAcquire.length == 2 && channelsToAcquire[0] >= channelsToAcquire[1]){
            throw new IllegalArgumentException("Channels must be in ascending order");
        }
        if(recordedFrames.size() != TOTAL_FRAMES){
            throw new IllegalArgumentException("Exactly " + TOTAL_FRAMES + " frames are required");
        }

        // Create a list containing all JSON requests
        List<String> jsonRequestsList = new ArrayList<>();
        for(int blockIndex=0; blockIndex<TOTAL_BLOCKS; blockIndex++){ // from 0 to 59
            // Calculate the frame indices for the current block
            int startIndex = blockIndex * FRAMES_PER_BLOCK; // e.g., Block 0: startIndex = 0 * 1000 = 0
            int endIndex = startIndex + FRAMES_PER_BLOCK - 1; // e.g., Block 0 = endIndex = 0 + 1000 - 1 = 999

            // Create the data object
            JsonObject data = new JsonObject();
            data.addProperty("monitoringSessionID", monitoringSessionID);
            data.addProperty("samplingFrequency", samplingFrequency);
            data.add("channelsToAcquire", gson.toJsonTree(channelsToAcquire));
            data.addProperty("blockIndex", blockIndex);
            data.addProperty("totalBlocks", TOTAL_BLOCKS);

            // Create the JSON array containing the frames of this block
            JsonArray oneBlockFramesArray = new JsonArray();
            for(int frameIndex=startIndex; frameIndex<=endIndex; frameIndex++){
                Frame frame = recordedFrames.get(frameIndex);

                // Create the JSON array containing the samples of one frame
                JsonArray oneFrameArray = new JsonArray();

                for(int channelIndex=0; channelIndex<channelsToAcquire.length; channelIndex++){
                    oneFrameArray.add(frame.analog[channelIndex]); // extract the samples of the selected channel/(s)
                    // NOTE: BITalino.decode() stores the acquired samples consecutively, starting at analog[0],
                    //regardless of the physical channels selected
                }

                oneBlockFramesArray.add(oneFrameArray); // add the frame to the current block
            }

            data.add("frames", oneBlockFramesArray); // add the frames to data object

            // Build the common request structure
            JsonObject request = buildCommonRequestFields(SUBMIT_MONITORING, data);

            // Convert the request into a JSON string
            String jsonRequest = gson.toJson(request);
            // Add the JSON request to the list
            jsonRequestsList.add(jsonRequest); // add the serialized request to the list
        }
        return jsonRequestsList;
    }

    /**
     * Processes from JSON the server response after submitting ONE block of physiological monitoring data
     * @param json JSON-format string containing the server's response
     * @return -1 if the block was successfully submitted. Otherwise, the parsed index of the failed block
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    public int fromJsonMonitoring(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, SUBMIT_MONITORING);

        // Interpret the response status
        String status = response.get("status").getAsString();

        // CASE 1: successful submission of the monitoring bock
        if(OK.equals(status)){
            return SUCCESSFUL_SUBMISSION;
        } else{ // CASE 2: unsuccessful submission of the monitoring block
            // Validate that the structure of the "data" field is a JsonObject
            if(!response.get("data").isJsonObject()){
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                        "The data field must contain a JSON object");
            }

            // Extract the data from the unsuccessful response
            JsonObject data = response.getAsJsonObject("data");

            // Validate the received block index
            validateIntegerFieldWithinDataField(data, "blockIndex", 0, TOTAL_BLOCKS-1);

            // Extract the failed block index
            int blockIndex = data.get("blockIndex").getAsBigDecimal().intValueExact();
            return blockIndex;
        }
    }

    /**
     * Reads the "info" field of a server's response, for example the reason why a monitoring block was rejected.
     * @param json JSON-format string containing the server's response
     * @return the text of the "info" field, or a general message if the response has no "info"
     */
    public String fromJsonInfo(String json){
        // NOTE: fromJsonMonitoring() only returns the index of the rejected block, so the controller uses this method to show the
        //reason to the patient
        try{
            JsonObject response = gson.fromJson(json, JsonObject.class);
            if(response != null && response.has("info") && response.get("info").isJsonPrimitive()){
                return response.get("info").getAsString();
            }
        } catch (JsonSyntaxException e) {
            // not valid JSON: we return the general message below
        }
        return "the hospital server did not accept the data";
    }

    /**
     * Converts to JSON a new monitoring session whose physiological acquisition has been successfully completed but which
     * has not yet been inserted into the database.
     * @param monitoringSession monitoring session to be submitted
     * @return the JSON-format monitoring session request
     */
    public String toJsonMonitoringSession(MonitoringSession monitoringSession){
        // Guard clauses to validate the case in which the constructor that allows null values in MonitoringSession has been
        //passed as null value parameter
        Objects.requireNonNull(monitoringSession, "The monitoring session cannot be null");
        if(monitoringSession.getMonitoringSessionID() != null){
            throw new IllegalArgumentException("The monitoring session already has an assigned ID");
        }
        if(monitoringSession.getSignsAndSymptomsID() == null){
            throw new IllegalArgumentException("The monitoring session must have an associated signs and symptoms questionnaire ID");
        }
        Objects.requireNonNull(monitoringSession.getStartTime(), "The start time cannot be null");
        Objects.requireNonNull(monitoringSession.getEndTime(), "The end time cannot be null");
        if(monitoringSession.getMonitoringState() != MonitoringState.PENDING_SUBMISSION){
            throw new IllegalArgumentException("The monitoring session must be pending submission");
        }
        if(monitoringSession.getSignalMeasured() == SignalMeasured.NONE){
            throw new IllegalArgumentException("At least one physiological signal must be measured");
        }

        // Create the data element
        JsonElement data = gson.toJsonTree(monitoringSession);

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(SUBMIT_MONITORING_SESSION, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the server's response after successfully storing the monitoring session metadata.
     * @param json JSON-format string containing the server's response
     * @return the parsed monitoring session ID generated by the database
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     * @throws IllegalStateException if the server returns ERROR
     */
    public int fromJsonMonitoringSession(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, SUBMIT_MONITORING_SESSION);

        // Interpret the response status
        String status = response.get("status").getAsString();
        if(ERROR.equals(status)){
            String info = "Unknown server error";
            if(response.has("info")){
                info = response.get("info").getAsString();
            }
            throw new IllegalStateException(info);
        }

        // Validate that the structure of the "data" field is a JSON object
        if(!response.get("data").isJsonObject()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                    "The data field must contain a JSON object");
        }

        // Extract the data from successful response
        JsonObject data = response.getAsJsonObject("data");

        // Validate the received ID
        validateIntegerFieldWithinDataField(data, "monitoringSessionID", 1, Integer.MAX_VALUE);

        // Extract the ID
        int monitoringSessionID = data.get("monitoringSessionID").getAsBigDecimal().intValueExact();
        return monitoringSessionID;
    }

    /**
     * Converts to JSON a request to retrieve the completed monitoring sessions associated to a particular patient.
     * @param patientID ID of the patient whose monitoring sessions are to be retrieved
     * @return the JSON-format request
     */
    public String toJsonGetMonitoringSessions(int patientID){
        // Guard clause. NOTE: in this case we have to maintain this sanity check because this method receives one int
        //value rather than an object whose constructor has already validated its attributes
        if(patientID <= 0){
            throw new IllegalArgumentException("The patient ID must be positive");
        }

        // Create the data object
        JsonObject data = new JsonObject();
        data.addProperty("patientID", patientID);

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(GET_MONITORING_SESSIONS, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the server's response containing the completed monitoring sessions associated with a particular patient.
     * @param json JSON-format string containing the server's response
     * @return the parsed list of the patient's monitoring sessions
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     * @throws IllegalStateException if the server returns ERROR
     */
    public List<MonitoringSession> fromJsonGetMonitoringSessions(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, GET_MONITORING_SESSIONS);

        // Interpret the response status
        String status = response.get("status").getAsString();
        if(ERROR.equals(status)){
            String info = "Unknown server error";

            if(response.has("info")){
                info = response.get("info").getAsString();
            }
            throw new IllegalStateException(info);
        }

        // Validate that the structure of the "data" field is a JsonArray
        if(!response.get("data").isJsonArray()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                    "The data field must contain a JSON array");
        }

        // Extract the data from the successful response
        JsonArray monitoringSessionsArray = response.get("data").getAsJsonArray();

        // Create a list containing the parsed monitoring sessions
        List<MonitoringSession> parsedMonitoringSessionsList = new ArrayList<>();
        for(JsonElement element : monitoringSessionsArray){ // we iterate over the JSON array and parse
            //each monitoring session individually
            // Validate the structure of each array element
            if(!element.isJsonObject()){
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                        "Each monitoring session must be a JSON object");
            }
            // Validate the JSON representation of a MonitoringSession int attributes (represented as Number in JSON)
            JsonObject monitoringSession = element.getAsJsonObject();
            validateIntegerFieldWithinDataField(monitoringSession, "monitoringSessionID", 1, Integer.MAX_VALUE);
            validateIntegerFieldWithinDataField(monitoringSession, "patientID", 1, Integer.MAX_VALUE);
            validateIntegerFieldWithinDataField(monitoringSession, "signsAndSymptomsID", 1, Integer.MAX_VALUE);

            // Validate JSON representation of a MonitoringSession object-type attributes (represented as String in JSON)
            validateStringFieldWithinDataField(monitoringSession, "startTime");
            validateStringFieldWithinDataField(monitoringSession, "endTime");
            validateStringFieldWithinDataField(monitoringSession, "monitoringState");
            validateStringFieldWithinDataField(monitoringSession, "signalMeasured");

            MonitoringSession parsedMonitoringSession;
            try{
                parsedMonitoringSession = gson.fromJson(element, MonitoringSession.class);
            } catch (JsonSyntaxException e) {
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                        "The data field could not be converted into a MonitoringSession object");
            }

            parsedMonitoringSessionsList.add(parsedMonitoringSession); // add each parsed monitoring session to the list
        }

        return parsedMonitoringSessionsList;
    }

    /**
     * Converts to JSON a request to retrieve the doctors whose accounts have been approved by the administrator.
     * The server is responsible for filtering the doctors according to their account status.
     * @return the JSON-format request
     */
    public String toJsonGetDoctors(){
        // Create an empty data object
        JsonObject data = new JsonObject();

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(GET_DOCTORS, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the server's response containing the list of doctors whose accounts have been approved by the administrator.
     * @param json JSON-format string containing the server's response
     * @return the parsed list of approved doctors
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     * @throws IllegalStateException if the server returns ERROR
     */
    public List<Doctor> fromJsonGetDoctors(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, GET_DOCTORS);

        // Interpret the response status
        String status = response.get("status").getAsString();
        if(ERROR.equals(status)){
            String info = "Unknown server error";
            if(response.has("info")){
                info = response.get("info").getAsString();
            }
            throw new IllegalStateException(info);
        }

        // Validate that the structure of the "data" field is a JsonArray
        if(!response.get("data").isJsonArray()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                    "The data field must contain a JSON array");
        }

        // Extract the data from the successful response
        JsonArray doctorsArray = response.get("data").getAsJsonArray();

        // Create a list containing the parsed doctors
        List<Doctor> parsedDoctorsList = new ArrayList<>();
        for(JsonElement element : doctorsArray){ // we iterate over the JSON array and parse
            //each doctor individually
            // Validate the structure of each array element
            if(!element.isJsonObject()){
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                        "Each doctor must be a JSON object");
            }
            // Validate the JSON representation of a Doctor int attributes (represented as Number in JSON)
            JsonObject doctor = element.getAsJsonObject();
            validateIntegerFieldWithinDataField(doctor, "doctorID", 1, Integer.MAX_VALUE);

            // Validate JSON representation of a Doctor object-type attributes (represented as String in JSON)
            validateStringFieldWithinDataField(doctor, "name");
            validateStringFieldWithinDataField(doctor, "surname");
            validateStringFieldWithinDataField(doctor, "email");
            validateStringFieldWithinDataField(doctor, "doctorSpecialty");
            validateStringFieldWithinDataField(doctor, "gender");
            validateStringFieldWithinDataField(doctor, "status");

            Doctor parsedDoctor;
            try{
                parsedDoctor = gson.fromJson(element, Doctor.class);
            } catch (JsonSyntaxException e) {
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                        "The data field could not be converted into a Doctor object");
            }

            if(parsedDoctor.getStatus() != AccountStatus.APPROVED){ // If the server accidentally returns an unapproved doctor,
                //we detect that the server has not fulfilled the agreed JSON contract
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_FIELD_VALUE,
                        "The response contains a doctor without an approved account");
            }
            parsedDoctorsList.add(parsedDoctor); // add the doctor to the list
        }

        return parsedDoctorsList;
    }

    /**
     * Converts to JSON a request to assign an approved doctor to a particular patient.
     * @param patientID ID of the patient requesting the assignment
     * @param doctorID ID of the doctor selected by the patient
     * @return the JSON-format request
     */
    public String toJsonChooseDoctor(int patientID, int doctorID){
        // Guard clause. NOTE: in this case we have to maintain these sanity checks because this method receives two int
        //values rather than an object whose constructor has already validated its attributes
        if(patientID <= 0){
            throw new IllegalArgumentException("The patient ID must be positive");
        }
        if(doctorID <= 0){
            throw new IllegalArgumentException("The doctor ID must be positive");
        }

        // Create the data object
        JsonObject data = new JsonObject();
        data.addProperty("patientID", patientID);
        data.addProperty("doctorID", doctorID);

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(CHOOSE_DOCTOR, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the server's response after assigning the selected doctor to the patient.
     * @param json JSON-format string containing the server's response
     * @return true if the doctor was assigned successfully. Otherwise, false
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    public boolean fromJsonChooseDoctor(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, CHOOSE_DOCTOR);

        // Interpret the response status
        String status = response.get("status").getAsString();
        boolean isASuccessfulResponse = OK.equals(status);
        return isASuccessfulResponse;
    }

    /**
     * Converts to JSON a request to update an existing patient's personal information in the database.
     * @param patient Patient object containing updated information
     * @return the JSON-format request ready to be sent to the server
     */
    public String toJsonUpdatePatientInfo(Patient patient){
        // Guard clause
        Objects.requireNonNull(patient, "The patient cannot be null");

        // Create the data object
        JsonObject data = new JsonObject();
        data.addProperty("patientID", patient.getPatientID());
        data.addProperty("name", patient.getName());
        data.addProperty("surname", patient.getSurname());
        data.addProperty("email", patient.getEmail());
        data.addProperty("phoneNumber", patient.getPhoneNumber());
        data.add("dateOfBirth", gson.toJsonTree(patient.getDateOfBirth()));

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(UPDATE_PATIENT_INFO, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the server's response after updating a patient's personal information.
     * @param json JSON-format string containing the server's response
     * @return true if the patient's information was successfully updated. Otherwise, false
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    public boolean fromJsonUpdatePatientInfo(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, UPDATE_PATIENT_INFO);

        // Interpret the response status
        String status = response.get("status").getAsString();
        boolean isASuccessfulResponse = OK.equals(status);
        return isASuccessfulResponse;
    }

    /**
     * Converts to JSON a request to retrieve all the signs and symptoms questionnaires associated with a patient's
     * completed monitoring sessions.
     * @param patientID ID of the patient whose questionnaires are requested
     * @return the JSON-format request
     */
    public String toJsonGetSignsAndSymptomsQuestionnaires(int patientID){
        // Guard clause. NOTE: in this case we have to maintain this sanity check because this method receives one int
        //value rather than an object whose constructor has already validated its attributes
        if(patientID <= 0){
            throw new IllegalArgumentException("The patient ID must be positive");
        }
        // Create the data object
        JsonObject data = new JsonObject();
        data.addProperty("patientID", patientID);

        // Build the common request structure
        JsonObject request = buildCommonRequestFields(GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES, data);

        // Convert the request into a JSON string
        String jsonRequest = gson.toJson(request);
        return jsonRequest;
    }

    /**
     * Processes from JSON the server's response containing the signs and symptoms questionnaire associated with a
     * patient's completed monitoring sessions.
     * @param json JSON-format string containing the server's response
     * @return the parsed list of signs and symptoms questionnaires
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     * @throws IllegalStateException if the server returns ERROR     */
    public List<SignsAndSymptoms> fromJsonGetSignsAndSymptomsQuestionnaires(String json) throws PatientProtocolException {
        // Convert the JSON string into a JsonObject
        JsonObject response;
        try{
            response = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new PatientProtocolException(PatientProtocolErrorTypes.MALFORMED_JSON, e);
        }

        // Validate the common response fields
        validateFromJsonResponse(response, GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES);

        // Interpret the response status
        String status = response.get("status").getAsString();
        if(ERROR.equals(status)){
            String info = "Unknown server error";
            if(response.has("info")){
                info = response.get("info").getAsString();
            }
            throw new IllegalStateException(info);
        }

        // Validate that the structure of the "data" field is a JsonArray
        if(!response.get("data").isJsonArray()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                    "The data field must contain a JSON array");
        }

        // Extract the data from the successful response
        JsonArray signsAndSymptomsArray = response.get("data").getAsJsonArray();

        // Create a list containing the parsed questionnaires
        List<SignsAndSymptoms> parsedSignsAndSymptomsList = new ArrayList<>();
        for(JsonElement element : signsAndSymptomsArray){ // we iterate over the JSON array and parse
            //each questionnaire individually
            // Validate the structure of each array element
            if(!element.isJsonObject()){
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                        "Each signs and symptoms questionnaire must be a JSON object");
            }

            // Validate the JSON representation of a SignsAndSymptoms int attributes (represented as Number in JSON)
            JsonObject questionnaire = element.getAsJsonObject();
            validateIntegerFieldWithinDataField(questionnaire, "signsAndSymptomsID", 1, Integer.MAX_VALUE);
            validateIntegerFieldWithinDataField(questionnaire, "patientID", 1, Integer.MAX_VALUE);
            validateIntegerFieldWithinDataField(questionnaire, "ticSeverityLevel", 1, 5);
            validateIntegerFieldWithinDataField(questionnaire, "stressLevel", 1, 5);
            validateIntegerFieldWithinDataField(questionnaire, "fatigueLevel", 1, 5);
            validateIntegerFieldWithinDataField(questionnaire, "dailyLifeInterferenceLevel", 1, 5);

            // Validate the JSON representation of a SignsAndSymptoms boolean attributes (represented as boolean in JSON)
            validateBooleanFieldWithinDataField(questionnaire, "hasMotorTics");
            validateBooleanFieldWithinDataField(questionnaire, "hasVocalTics");
            validateBooleanFieldWithinDataField(questionnaire, "hasMuscleTension");
            validateBooleanFieldWithinDataField(questionnaire, "hasPremonitoryUrge");

            SignsAndSymptoms parsedSignsAndSymptoms;
            try{
                parsedSignsAndSymptoms = gson.fromJson(element, SignsAndSymptoms.class);
            } catch (JsonSyntaxException e) {
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_DATA_STRUCTURE,
                        "The data field could not be converted into a SignsAndSymptoms object");
            }
            parsedSignsAndSymptomsList.add(parsedSignsAndSymptoms); // add the parsed questionnaire to the list
        }

        return parsedSignsAndSymptomsList;
    }

    // TODO FIND OUT WHERE DO WE STORE THE RECORDING IN FLIES? SHOULD THERE BE A REFERENCE TO THEM IN THE DB?


    // Private helper methods

    /**
     * Builds the common JSON request structure with a type, action and data fields.
     * @param action requested action to the server
     * @param data data to be transmitted to the server
     * @return the common JSON request structure
     */
    private JsonObject buildCommonRequestFields(String action, JsonElement data){
        JsonObject request = new JsonObject();
        request.addProperty("type", REQUEST);
        request.addProperty("action", action);
        request.add("data", data);
        // NOTE: the actual conversion into a JSON-format string will take place within each corresponding public method
        return request;
    }

    /**
     * Validates the common fields present in every server's response: "type", "action" and "status".
     * This method also determines whether the "data" field is required based on the "action" and "status" field.
     * @param response response JSON object containing the server's response
     * @param expectedAction action associated with the server's response
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    private void validateFromJsonResponse(JsonObject response, String expectedAction) throws PatientProtocolException{
        // Validate that the server's response is not null
        if(response == null){
            throw new PatientProtocolException(PatientProtocolErrorTypes.NULL_RESPONSE);
        }
        // Check that the required fields exist and are not null
        String[] requiredFields = {"type", "action", "status"};
        for(String field : requiredFields){
            if(!response.has(field) || !response.get(field).isJsonPrimitive() || !response.get(field).getAsJsonPrimitive().isString()){
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_COMMON_FIELD);
            }
        }

        // Reject any extra/unexpected fields
        for (String key : response.keySet()) {
            if (!"type".equals(key) && !"action".equals(key) && !"status".equals(key) && !"data".equals(key) && !"info".equals(key)) {
                throw new PatientProtocolException(PatientProtocolErrorTypes.UNEXPECTED_FIELD);
            }
        }

        // Extract the common fields for validation
        String type = response.get("type").getAsString();
        String action = response.get("action").getAsString();
        String status = response.get("status").getAsString();

        if (!RESPONSE.equals(type)) { // Validate the response type
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_RESPONSE_TYPE);
        }
        if (!expectedAction.equals(action)) { // Validate the response action
            throw new PatientProtocolException(PatientProtocolErrorTypes.UNEXPECTED_ACTION);
        }
        if (!OK.equals(status) && !ERROR.equals(status)) { // Validate the response status
            // NOTE: A server "ERROR" status indicates an unsuccessful operation, not necessarily a malformed response
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_RESPONSE_STATUS);
        }

        // Validate the presence of the "data" field when required
        if(isDataFieldRequired(expectedAction, status)){ // Checks whether the "data" field is required
            if(!response.has("data") || response.get("data").isJsonNull()){
                throw new PatientProtocolException(PatientProtocolErrorTypes.MISSING_DATA);
            }
        }

        // Validate the optional "info" field
        if(response.has("info")){
            JsonElement info = response.get("info");
            if(!info.isJsonPrimitive() || !info.getAsJsonPrimitive().isString()){
                throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_INFO_FIELD);
                // NOTE: we don't explicitly check if the "info" field isJsonNull() because a JsonNull is not a JsonPrimitive
            }
        }
    }

    /**
     * Determines whether the "data" field is required according to the action and status of the server's response.
     * @param expectedAction action associated with the server's response
     * @param status previously validated response status
     * @return true if the "data" filed is required, or false otherwise
     * @throws IllegalArgumentException if the action expected action is not supported
     */
    private boolean isDataFieldRequired(String expectedAction, String status){
        switch (expectedAction){
            // Actions that require the "data" field on successful responses
            case USER_REGISTRATION: // this action returns the userId in the "data" field
            case LOGIN: // this action returns a Patient object in the "data" field
            case SUBMIT_SIGNS_AND_SYMPTOMS: // this action returns in the "data" field the signsAndSymptomsID generated by the database
            case SUBMIT_MONITORING_SESSION: // this action returns in the "data" field the monitoringSessionID generated by the database
            case GET_MONITORING_SESSIONS: // this action returns the List<MonitoringSession> in the "data" field
            case GET_DOCTORS: // this action returns the List<Doctor> in the "data" field
            case GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES: // this action returns the List<SignsAndSymptoms> in the "data" field
                return OK.equals(status);

            // Actions that DOES NOT require the "data" field, since they are confirmation-only actions
            case CLIENT_REGISTRATION: // this action returns just a confirmation or error string (OK/ERROR) in the "status" field
            case CHOOSE_DOCTOR: // this action returns just a confirmation or error string (OK/ERROR) in the "status" field
            case UPDATE_PATIENT_INFO: // this action returns just a confirmation or error string (OK/ERROR) in the "status" field
                return false;

            // Special case: monitoring requires data only on unsuccessful responses
            case SUBMIT_MONITORING:
                return ERROR.equals(status); // this action returns just a confirmation string (OK) in the "status" field when the monitoring was successful
                            // Otherwise, the blockIndex which cannot be submitted
            }

        throw new IllegalArgumentException("Unexpected action");
        // NOTE: we don't declare PatientProtocolException(PatientProtocolErrorTypes.UNEXPECTED_ACTION) because we are evaluating
        //the expected action supplied by our own application, not the action received from the server. So this is not a
        //protocol exception, it could be that the programmer supplies an unsupported expected action
    }

    /**
     * Validates the presence, type and allowed range of an integer field from the server's response.
     * @param data JSON data object received from the server's response
     * @param fieldName JSON-format string field received from the server
     * @param minValue minimum value allowed
     * @param maxValue maximum value allowed
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    private void validateIntegerFieldWithinDataField(JsonObject data, String fieldName, int minValue, int maxValue) throws PatientProtocolException{
        // Validate the presence and type of the field
        if(!data.has(fieldName) || !data.get(fieldName).isJsonPrimitive() || !data.get(fieldName).getAsJsonPrimitive().isNumber()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_INTEGER_FIELD, fieldName);
        }

        // Validate that the number is an integer
        int value;
        try{
            value = data.get(fieldName).getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException e){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_INTEGER_FIELD, e);
        }

        // Validate the allowed range
        if(value < minValue || value > maxValue){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_INTEGER_FIELD,
                    "The field " + fieldName + " is outside the allowed range");
        }
    }

    /**
     * Validates the presence, type and nonblank content of a string from the server's response.
     * @param data JSON data object received from the server's response
     * @param fieldName JSON-format string field received from the server
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    private void validateStringFieldWithinDataField(JsonObject data, String fieldName) throws PatientProtocolException{
        // Validate the presence and type of the field
        if(!data.has(fieldName) || !data.get(fieldName).isJsonPrimitive() || !data.get(fieldName).getAsJsonPrimitive().isString()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_STRING_FIELD, fieldName);
        }

        // Validate the content of the field
        if(data.get(fieldName).getAsString().isBlank()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_STRING_FIELD,fieldName);
        }
    }

    /**
     * Validates the presence and type of a boolean field from the server's response.
     * @param data JSON data object received from the server's response
     * @param fieldName JSON-format string field received from the server
     * @throws PatientProtocolException if the server's response does not fulfill the established protocol
     */
    private void validateBooleanFieldWithinDataField(JsonObject data, String fieldName) throws PatientProtocolException{
        // Validate the presence and type of the field
        if(!data.has(fieldName) || !data.get(fieldName).isJsonPrimitive() || !data.get(fieldName).getAsJsonPrimitive().isBoolean()){
            throw new PatientProtocolException(PatientProtocolErrorTypes.INVALID_BOOLEAN_FIELD, fieldName);
        }
    }
    // TODO CREATE DEDICATED PROTOCOL EXCEPTIONS FOR THE VALIDATE METHODS -> AN EXCEPTION OCCURS WHEN THE PROTOCOL IS NOT
    //FULFILLED, WHICH IS AN UNEXPECTED EVENT!
}