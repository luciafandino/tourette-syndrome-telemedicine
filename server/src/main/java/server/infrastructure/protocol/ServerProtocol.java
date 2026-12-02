
package server.infrastructure.protocol;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import server.exceptions.InvalidInputException;
import server.model.*;
import server.model.enums.Gender;
import server.model.enums.MonitoringState;
import server.model.enums.Role;
import server.model.enums.SignalMeasured;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Text-based protocol of the TicTrack server: it converts the JSON lines received from the patient application and
 * from the doctor application into Java objects, and the results of the server into JSON response lines.
 *
 * Every message is ONE JSON object in ONE line (the line break "\n" marks the end of the message).
 *  Request (client to server): {"type":"REQUEST","action":"LOGIN","data":{...}}
 *  Response (server to client): {"type":"RESPONSE","action":"LOGIN","status":"OK"|"ERROR","data":...,"info":"..."}
 *
 * This class is the server-side partner of PatientProtocol (patient application) and DoctorProtocol (doctor
 * application): the action names, the field names and the monitoring constants are exactly the same in the classes.
 * This class only reads and writes JSON. It never uses the database: that is the job of the ServerController and
 * the services. It has no state that changes, so one single object can be shared by all the client threads.
 * The server never trusts the client: every field is checked here (type and range) before it is used.
 */
public class ServerProtocol {
    // Message types
    public static final String REQUEST = "REQUEST";
    public static final String RESPONSE = "RESPONSE";

    // Patient actions
    public static final String USER_REGISTRATION = "USER_REGISTRATION";
    public static final String CLIENT_REGISTRATION = "CLIENT_REGISTRATION";
    public static final String LOGIN = "LOGIN";
    public static final String SUBMIT_SIGNS_AND_SYMPTOMS = "SUBMIT_SIGNS_AND_SYMPTOMS";
    public static final String SUBMIT_MONITORING_SESSION = "SUBMIT_MONITORING_SESSION";
    public static final String SUBMIT_MONITORING = "SUBMIT_MONITORING";
    public static final String GET_MONITORING_SESSIONS = "GET_MONITORING_SESSIONS";
    public static final String GET_DOCTORS = "GET_DOCTORS";
    public static final String CHOOSE_DOCTOR = "CHOOSE_DOCTOR";
    public static final String UPDATE_PATIENT_INFO = "UPDATE_PATIENT_INFO";
    public static final String GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES = "GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES";

    // Doctor actions
    public static final String DOCTOR_REGISTRATION = "DOCTOR_REGISTRATION";
    public static final String DOCTOR_LOGIN = "DOCTOR_LOGIN";
    public static final String GET_ASSIGNED_PATIENTS = "GET_ASSIGNED_PATIENTS";
    public static final String GET_PATIENT_SIGNS_AND_SYMPTOMS = "GET_PATIENT_SIGNS_AND_SYMPTOMS";
    public static final String GET_PATIENT_MONITORING_SESSIONS = "GET_PATIENT_MONITORING_SESSIONS";
    public static final String GET_MONITORING_SIGNAL = "GET_MONITORING_SIGNAL";
    public static final String SUBMIT_FEEDBACK = "SUBMIT_FEEDBACK";

    /** Used in an ERROR response when the action of the request could not be read at all */
    public static final String UNKNOWN_ACTION = "UNKNOWN";

    // Response status
    public static final String OK = "OK";
    public static final String ERROR = "ERROR";

    // Monitoring constants (they must be the same as in PatientProtocol)
    public static final int SAMPLING_FREQUENCY = 100; // Hz
    public static final int MONITORING_DURATION_SECONDS = 10 * 60; // 600 s = 10 minutes
    public static final int TOTAL_FRAMES = SAMPLING_FREQUENCY * MONITORING_DURATION_SECONDS; // 60000
    public static final int FRAMES_PER_BLOCK = 1000;
    public static final int TOTAL_BLOCKS = TOTAL_FRAMES / FRAMES_PER_BLOCK; // 60
    public static final int EMG_CHANNEL = 0; // BITalino A1 (the same numbers as in StartCancelMonitoringPanel)
    public static final int ECG_CHANNEL = 1; // BITalino A2
    private static final int MAX_SAMPLE_VALUE = 1023; // A1-A4 of the BITalino have 10 bits: values from 0 to 1023
    public static final int SUCCESSFUL_SUBMISSION = -1;

    private final Gson gson;

    /**
     * Creates the Gson object with the same two type adapters as PatientProtocol, so that dates travel as text:
     * LocalDate as "2004-03-15" and LocalDateTime as "2026-11-29T10:15:30".
     */
    public ServerProtocol() {
        GsonBuilder gsonBuilder = new GsonBuilder();
        gsonBuilder.registerTypeAdapter(LocalDateTime.class, new TypeAdapter<LocalDateTime>() {
            @Override
            public void write(JsonWriter out, LocalDateTime value) throws IOException {
                out.value(value.toString());
            }

            @Override
            public LocalDateTime read(JsonReader in) throws IOException {
                return LocalDateTime.parse(in.nextString());
            }
        }.nullSafe()); // nullSafe(): a null date is written as null (and then left out) instead of crashing
        gsonBuilder.registerTypeAdapter(LocalDate.class, new TypeAdapter<LocalDate>() {
            @Override
            public void write(JsonWriter out, LocalDate value) throws IOException {
                out.value(value.toString());
            }

            @Override
            public LocalDate read(JsonReader in) throws IOException {
                return LocalDate.parse(in.nextString());
            }
        }.nullSafe());
        // NOTE: we do not call setPrettyPrinting(), so every JSON message is written in one single line
        this.gson = gsonBuilder.create();
    }

    /**
     * This methods serves to indicate the server which action is being requested by a client.
     * @param json
     * @return
     * @throws ServerProtocolException
     */
    public String getRequestAction(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);

        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateCommonRequestFields(request);
        return request.get("action").getAsString();
    }

    public User fromJsonUserRegistration(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, USER_REGISTRATION);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("username", "password", "role"));
        validateStringFieldWithinDataField(data, "username");
        validateStringFieldWithinDataField(data, "password");
        validateStringFieldWithinDataField(data, "role");

        String username = data.get("username").getAsString();
        String password = data.get("password").getAsString();
        String role = data.get("role").getAsString();

        if (!Role.PATIENT.name().equals(role)) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Invalid role for patient registration");
        }
        User user = new User(null, username, password, Role.PATIENT);
        return user;
        // NOTE: we don't do User user = gson.fromJson(data, User.class); because the client is not allowed to determine
        //attributes controlled by the server such as the user ID
    }

    public String toJsonUserRegistration(int userID) {
        if (userID <= 0) {
            throw new IllegalArgumentException("Invalid user ID");
        }

        JsonObject data = new JsonObject();
        data.addProperty("userID", userID);
        JsonObject response = buildJsonResponse(USER_REGISTRATION, OK);
        response.add("data", data);
        return gson.toJson(response);
    }

    public Patient fromJsonClientRegistration(String json) throws ServerProtocolException, InvalidInputException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }
        validateFromJsonRequest(request, CLIENT_REGISTRATION);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID", "assignedDoctorID", "name", "surname", "email", "dateOfBirth",
                "phoneNumber", "gender", "monitoringSessionList"));
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        validateIntegerFieldWithinDataField(data, "assignedDoctorID", -1, -1);
        validateStringFieldWithinDataField(data, "name");
        validateStringFieldWithinDataField(data, "surname");
        validateStringFieldWithinDataField(data, "email");
        validateStringFieldWithinDataField(data, "phoneNumber");
        validateStringFieldWithinDataField(data, "dateOfBirth");
        validateStringFieldWithinDataField(data, "gender");

        if (!data.has("monitoringSessionList") || !data.get("monitoringSessionList").isJsonArray()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_DATA_STRUCTURE);
        }
        if (!data.getAsJsonArray("monitoringSessionList").isEmpty()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "A new patient cannot have monitoring sessions");
        }

        int patientID = data.get("patientID").getAsInt();
        String name = data.get("name").getAsString();
        String surname = data.get("surname").getAsString();
        String email = data.get("email").getAsString();
        String phoneNumber = data.get("phoneNumber").getAsString();
        LocalDate dateOfBirth;

        try {
            dateOfBirth = LocalDate.parse(
                    data.get("dateOfBirth").getAsString());
        } catch (DateTimeParseException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, e);
        }

        Gender gender;
        try {
            gender = Gender.valueOf(data.get("gender").getAsString());
        } catch (IllegalArgumentException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, e);
        }
        Patient patient = new Patient(patientID, name, surname, email, dateOfBirth, phoneNumber, gender);
        return patient;
    }

    public String toJsonClientRegistration(boolean successful) {
        String status;
        if (successful) {
            status = OK;
        } else {
            status = ERROR;
        }
        JsonObject response = buildJsonResponse(CLIENT_REGISTRATION, status);
        return gson.toJson(response);
    }

    public User fromJsonLogin(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, LOGIN);

        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("username", "password"));
        validateStringFieldWithinDataField(data, "username");
        validateStringFieldWithinDataField(data, "password");
        String username = data.get("username").getAsString();
        String password = data.get("password").getAsString();

        User user = new User(username, password, Role.PATIENT);
        return user;
    }

    public String toJsonLogin(Patient patient) {
        Objects.requireNonNull(patient);
        JsonObject response = buildJsonResponse(LOGIN, OK);
        response.add("data", gson.toJsonTree(patient));
        return gson.toJson(response);
    }

    public SignsAndSymptoms fromJsonSignsAndSymptoms(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, SUBMIT_SIGNS_AND_SYMPTOMS);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID", "hasMotorTics", "hasVocalTics", "ticSeverityLevel", "hasMuscleTension",
                "hasPremonitoryUrge", "stressLevel", "fatigueLevel", "dailyLifeInterferenceLevel"));

        // Validate integer fields
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        validateIntegerFieldWithinDataField(data, "ticSeverityLevel", 1, 5);
        validateIntegerFieldWithinDataField(data, "stressLevel", 1, 5);
        validateIntegerFieldWithinDataField(data, "fatigueLevel", 1, 5);
        validateIntegerFieldWithinDataField(data, "dailyLifeInterferenceLevel", 1, 5);

        // Validate boolean fields
        validateBooleanFieldWithinDataField(data, "hasMotorTics");
        validateBooleanFieldWithinDataField(data, "hasVocalTics");
        validateBooleanFieldWithinDataField(data, "hasMuscleTension");
        validateBooleanFieldWithinDataField(data, "hasPremonitoryUrge");

        // Extract the validated fields
        int patientID = data.get("patientID").getAsInt();
        boolean hasMotorTics = data.get("hasMotorTics").getAsBoolean();
        boolean hasVocalTics = data.get("hasVocalTics").getAsBoolean();
        int ticSeverityLevel = data.get("ticSeverityLevel").getAsInt();
        boolean hasMuscleTension = data.get("hasMuscleTension").getAsBoolean();
        boolean hasPremonitoryUrge = data.get("hasPremonitoryUrge").getAsBoolean();
        int stressLevel = data.get("stressLevel").getAsInt();
        int fatigueLevel = data.get("fatigueLevel").getAsInt();
        int dailyLifeInterferenceLevel = data.get("dailyLifeInterferenceLevel").getAsInt();

        SignsAndSymptoms signsAndSymptoms = new SignsAndSymptoms(patientID, hasMotorTics, hasVocalTics, ticSeverityLevel, hasMuscleTension,
                hasPremonitoryUrge, stressLevel, fatigueLevel, dailyLifeInterferenceLevel);

        return signsAndSymptoms;
    }

    public String toJsonSignsAndSymptoms(int signsAndSymptomsID) {
        if (signsAndSymptomsID <= 0) {
            throw new IllegalArgumentException("Invalid signs and symptoms ID");
        }

        JsonObject data = new JsonObject();
        data.addProperty("signsAndSymptomsID", signsAndSymptomsID);
        JsonObject response = buildJsonResponse(SUBMIT_SIGNS_AND_SYMPTOMS, OK);
        response.add("data", data);
        return gson.toJson(response);
    }

    public MonitoringSession fromJsonMonitoringSession(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, SUBMIT_MONITORING_SESSION);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID", "signsAndSymptomsID", "startTime", "endTime", "monitoringState", "signalMeasured"));
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        validateIntegerFieldWithinDataField(data, "signsAndSymptomsID", 1, Integer.MAX_VALUE);
        validateStringFieldWithinDataField(data, "startTime");
        validateStringFieldWithinDataField(data, "endTime");
        validateStringFieldWithinDataField(data, "monitoringState");
        validateStringFieldWithinDataField(data, "signalMeasured");

        int patientID = data.get("patientID").getAsInt();
        int signsAndSymptomsID = data.get("signsAndSymptomsID").getAsInt();

        // Extract and validate timestamps
        LocalDateTime startTime;
        LocalDateTime endTime;

        try {
            startTime = LocalDateTime.parse(data.get("startTime").getAsString());
            endTime = LocalDateTime.parse(data.get("endTime").getAsString());
        } catch (DateTimeParseException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, e);
        }
        if (!endTime.isAfter(startTime)) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "End time must be after start time");
        }

        // Extract and validate enums
        MonitoringState monitoringState;
        SignalMeasured signalMeasured;

        try {
            monitoringState = MonitoringState.valueOf(data.get("monitoringState").getAsString());
            signalMeasured = SignalMeasured.valueOf(data.get("signalMeasured").getAsString());
        } catch (IllegalArgumentException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, e);
        }
        if (monitoringState != MonitoringState.PENDING_SUBMISSION) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Monitoring session must be pending submission");
        }
        if (signalMeasured == SignalMeasured.NONE) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Invalid signal measured");
        }

        MonitoringSession monitoringSession = new MonitoringSession(patientID, signsAndSymptomsID);
        monitoringSession.setStartTime(startTime);
        monitoringSession.setEndTime(endTime);
        monitoringSession.setMonitoringState(monitoringState);
        monitoringSession.setSignalMeasured(signalMeasured);
        return monitoringSession;
    }

    public String toJsonMonitoringSession(int monitoringSessionID) {
        if (monitoringSessionID <= 0) {
            throw new IllegalArgumentException("Invalid monitoring session ID");
        }

        JsonObject data = new JsonObject();
        data.addProperty("monitoringSessionID", monitoringSessionID);
        JsonObject response = buildJsonResponse(SUBMIT_MONITORING_SESSION, OK);
        response.add("data", data);
        return gson.toJson(response);
    }

    public String toJsonMonitoring(int submissionResult) {
        if (submissionResult < SUCCESSFUL_SUBMISSION || submissionResult >= TOTAL_BLOCKS) {
            throw new IllegalArgumentException("Invalid monitoring submission result");
        }

        JsonObject response;
        if (submissionResult == SUCCESSFUL_SUBMISSION) {
            response = buildJsonResponse(SUBMIT_MONITORING, OK);
        } else {
            response = buildJsonResponse(SUBMIT_MONITORING, ERROR);
            JsonObject data = new JsonObject();
            data.addProperty("blockIndex", submissionResult);
            response.add("data", data);
        }
        return gson.toJson(response);
    }

    public MonitoringBlock fromJsonMonitoring(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, SUBMIT_MONITORING);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("monitoringSessionID", "samplingFrequency", "channelsToAcquire", "blockIndex", "totalBlocks", "frames"));

        // Validate integer fields
        validateIntegerFieldWithinDataField(data, "monitoringSessionID", 1, Integer.MAX_VALUE);
        validateIntegerFieldWithinDataField(data, "samplingFrequency", SAMPLING_FREQUENCY, SAMPLING_FREQUENCY);
        validateIntegerFieldWithinDataField(data, "blockIndex", 0, TOTAL_BLOCKS - 1);
        validateIntegerFieldWithinDataField(data, "totalBlocks", TOTAL_BLOCKS, TOTAL_BLOCKS);

        // Extract integer fields
        int monitoringSessionID = data.get("monitoringSessionID").getAsInt();
        int samplingFrequency = data.get("samplingFrequency").getAsInt();
        int blockIndex = data.get("blockIndex").getAsInt();
        int totalBlocks = data.get("totalBlocks").getAsInt();

        // Validate channels
        if (!data.has("channelsToAcquire") || !data.get("channelsToAcquire").isJsonArray()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_DATA_STRUCTURE);
        }

        JsonArray channelsArray = data.getAsJsonArray("channelsToAcquire");
        if (channelsArray.size() < 1 || channelsArray.size() > 2) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Invalid number of channels");
        }

        // Extract channels
        int[] channelsToAcquire = new int[channelsArray.size()];
        for (int i = 0; i < channelsArray.size(); i++) {
            channelsToAcquire[i] = validateIntegerElement(channelsArray.get(i), EMG_CHANNEL, ECG_CHANNEL);
        }

        if (channelsToAcquire.length == 2 && (channelsToAcquire[0] != EMG_CHANNEL || channelsToAcquire[1] != ECG_CHANNEL)) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Invalid channel combination");
        }

        // Validate and extract frames
        int[][] frames = validateFrames(data, channelsToAcquire.length);

        // Construct the monitoring block
        MonitoringBlock monitoringBlock = new MonitoringBlock(monitoringSessionID, samplingFrequency, channelsToAcquire, blockIndex, totalBlocks, frames);
        return monitoringBlock;
    }

    public int fromJsonGetMonitoringSessions(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, GET_MONITORING_SESSIONS);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID"));
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        int patientID = data.get("patientID").getAsInt();
        return patientID;
    }

    public String toJsonGetMonitoringSessions(List<MonitoringSession> monitoringSessions) {
        Objects.requireNonNull(monitoringSessions);
        JsonObject response = buildJsonResponse(GET_MONITORING_SESSIONS, OK);
        response.add("data", gson.toJsonTree(monitoringSessions));
        return gson.toJson(response);
    }

    public String toJsonGetDoctors(List<Doctor> doctors) {
        Objects.requireNonNull(doctors);
        JsonObject response = buildJsonResponse(GET_DOCTORS, OK);
        response.add("data", gson.toJsonTree(doctors));
        return gson.toJson(response);
    }

    public void fromJsonGetDoctors(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, GET_DOCTORS);

        JsonObject data = request.getAsJsonObject("data");
        if (!data.keySet().isEmpty()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.UNEXPECTED_FIELD);
        }
    }

    public int[] fromJsonChooseDoctor(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, CHOOSE_DOCTOR);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID", "doctorID"));
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        validateIntegerFieldWithinDataField(data, "doctorID", 1, Integer.MAX_VALUE);
        int patientID = data.get("patientID").getAsInt();
        int doctorID = data.get("doctorID").getAsInt();
        return new int[]{patientID, doctorID};
    }

    public String toJsonChooseDoctor(boolean successful) {
        String status;
        if (successful) {
            status = OK;
        } else {
            status = ERROR;
        }
        JsonObject response = buildJsonResponse(CHOOSE_DOCTOR, status);
        return gson.toJson(response);
    }


    public Patient fromJsonUpdatePatientInfo(String json, Patient existingPatient) throws ServerProtocolException, InvalidInputException {
        // TODO IT IS THE RESPONSIBILITY OF THE PATIENT SERVICE TO RETRIEVE THE AUTHENTICATED PATIENT'S CURRENT INFO
        // THE IMPLICATIONS IF THIS DECISIONS IS THAT NOW ServerProtocol COMBINES INFORMATION TO RECONSTRUCT A COMPLETE PATIENT
        //OBJECT RATHER THAN PROCESSING FROM JSON
        Objects.requireNonNull(existingPatient);

        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(
                    ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, UPDATE_PATIENT_INFO);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID", "name", "surname", "email", "phoneNumber", "dateOfBirth"));

        // Validate the received attributes
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        validateStringFieldWithinDataField(data, "name");
        validateStringFieldWithinDataField(data, "surname");
        validateStringFieldWithinDataField(data, "email");
        validateStringFieldWithinDataField(data, "phoneNumber");
        validateStringFieldWithinDataField(data, "dateOfBirth");

        // Extract the received attributes
        int patientID = data.get("patientID").getAsInt();
        String name = data.get("name").getAsString();
        String surname = data.get("surname").getAsString();
        String email = data.get("email").getAsString();
        String phoneNumber = data.get("phoneNumber").getAsString();

        LocalDate dateOfBirth;

        try {
            dateOfBirth = LocalDate.parse(data.get("dateOfBirth").getAsString());
        } catch (DateTimeParseException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, e);
        }
        // Verify that both objects refer to the same patient
        if (patientID != existingPatient.getPatientID()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Patient IDs do not match");
        }

        // Construct the complete updated Patient object
        Patient updatedPatient = new Patient(patientID, existingPatient.getAssignedDoctorID(), name, surname, email, dateOfBirth,
                phoneNumber, existingPatient.getGender(), existingPatient.getMonitoringSessionList());

        return updatedPatient;
    }

    public String toJsonUpdatePatientInfo(boolean successful) {
        String status;
        if (successful) {
            status = OK;
        } else {
            status = ERROR;
        }

        JsonObject response = buildJsonResponse(UPDATE_PATIENT_INFO, status);
        return gson.toJson(response);
    }

    public int fromJsonGetSignsAndSymptomsQuestionnaires(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID"));
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        int patientID = data.get("patientID").getAsInt();
        return patientID;
    }

    public String toJsonGetSignsAndSymptomsQuestionnaires(List<SignsAndSymptoms> questionnaires) {
        Objects.requireNonNull(questionnaires);
        JsonObject response = buildJsonResponse(GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES, OK);
        response.add("data", gson.toJsonTree(questionnaires));
        return gson.toJson(response);
    }

    public String toJsonError(String action, String info) {
        Objects.requireNonNull(action);
        Objects.requireNonNull(info);

        if (info.isBlank()) {
            throw new IllegalArgumentException("Error information cannot be empty");
        }
        if (SUBMIT_MONITORING.equals(action)) {
            throw new IllegalArgumentException("Monitoring errors require a block index");
        }

        JsonObject response = buildJsonResponse(action, ERROR);
        response.addProperty("info", info);
        return gson.toJson(response);
    }

    public String toJsonMonitoringError(int blockIndex, String info) {
        Objects.requireNonNull(info);

        if (blockIndex < 0 || blockIndex >= TOTAL_BLOCKS) {
            throw new IllegalArgumentException("Invalid block index");
        }
        if (info.isBlank()) {
            throw new IllegalArgumentException("Error information cannot be empty");
        }

        JsonObject data = new JsonObject();
        data.addProperty("blockIndex", blockIndex);
        JsonObject response = buildJsonResponse(SUBMIT_MONITORING, ERROR);
        response.add("data", data);
        response.addProperty("info", info);
        return gson.toJson(response);
    }

    // PRIVATE HELPER METHODS
    private JsonObject buildJsonResponse(String action, String status) {
        Objects.requireNonNull(action);
        Objects.requireNonNull(status);

        if (!isKnownAction(action) && !UNKNOWN_ACTION.equals(action)) {
            throw new IllegalArgumentException("Invalid action");
        }
        if (!OK.equals(status) && !ERROR.equals(status)) {
            throw new IllegalArgumentException("Invalid response status");
        }

        JsonObject response = new JsonObject();

        response.addProperty("type", RESPONSE);
        response.addProperty("action", action);
        response.addProperty("status", status);
        return response;
    }

    private void validateCommonRequestFields(JsonObject request) throws ServerProtocolException {
        // Guard clauses
        if (request == null) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.NULL_REQUEST);
        }
        if (!request.has("type") || !request.has("action")) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_COMMON_FIELD);
        }
        if (!request.get("type").isJsonPrimitive() || !request.get("type").getAsJsonPrimitive().isString()
                || !request.get("action").isJsonPrimitive() || !request.get("action").getAsJsonPrimitive().isString()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_COMMON_FIELD);
        }

        for (String field : request.keySet()) {
            if (!Set.of("type", "action", "data").contains(field)) {
                throw new ServerProtocolException(ServerProtocolErrorTypes.UNEXPECTED_FIELD, "Unexpected request field: " + field);
            }
        }
        if (!REQUEST.equals(request.get("type").getAsString())) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_REQUEST_TYPE);
        }

        String action = request.get("action").getAsString();
        if (!isKnownAction(action)) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.UNEXPECTED_ACTION);
        }
        if (!request.has("data") || request.get("data").isJsonNull()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MISSING_DATA);
        }
        if (!request.get("data").isJsonObject()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_DATA_STRUCTURE);
        }
    }

    private void validateFromJsonRequest(JsonObject request, String expectedAction) throws ServerProtocolException {
        // Guard clause
        if (expectedAction == null || !isKnownAction(expectedAction)) {
            throw new IllegalArgumentException("Unexpected expected action");
        }
        validateCommonRequestFields(request);
        String action = request.get("action").getAsString();

        if (!expectedAction.equals(action)) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.UNEXPECTED_ACTION);
        }
    }

    private boolean isKnownAction(String action) {
        switch (action) {
            case USER_REGISTRATION:
            case CLIENT_REGISTRATION:
            case LOGIN:
            case SUBMIT_SIGNS_AND_SYMPTOMS:
            case SUBMIT_MONITORING_SESSION:
            case SUBMIT_MONITORING:
            case GET_MONITORING_SESSIONS:
            case GET_DOCTORS:
            case CHOOSE_DOCTOR:
            case UPDATE_PATIENT_INFO:
            case GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES:
            case DOCTOR_REGISTRATION:
            case DOCTOR_LOGIN:
            case GET_ASSIGNED_PATIENTS:
            case GET_PATIENT_SIGNS_AND_SYMPTOMS:
            case GET_PATIENT_MONITORING_SESSIONS:
            case GET_MONITORING_SIGNAL:
            case SUBMIT_FEEDBACK:
                return true;
        }
        return false;
    }

    private void validateIntegerFieldWithinDataField(JsonObject data, String fieldName, int minValue, int maxValue) throws ServerProtocolException {
        if (!data.has(fieldName)) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_INTEGER_FIELD, "Missing integer field: " + fieldName);
        }
        validateIntegerElement(data.get(fieldName), minValue, maxValue);
    }

    private void validateStringFieldWithinDataField(JsonObject data, String fieldName) throws ServerProtocolException {
        if (!data.has(fieldName) || !data.get(fieldName).isJsonPrimitive() || !data.get(fieldName).getAsJsonPrimitive().isString()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_STRING_FIELD, "Invalid string field: " + fieldName);
        }
        if (data.get(fieldName).getAsString().isBlank()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Empty string field: " + fieldName);
        }
    }

    private void validateBooleanFieldWithinDataField(JsonObject data, String fieldName) throws ServerProtocolException {
        if (!data.has(fieldName) || !data.get(fieldName).isJsonPrimitive() || !data.get(fieldName).getAsJsonPrimitive().isBoolean()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_BOOLEAN_FIELD, "Invalid boolean field: " + fieldName);
        }
    }

    private void validateAllowedDataFields(JsonObject data, Set<String> allowedFields) throws ServerProtocolException {
        for (String field : data.keySet()) {
            if (!allowedFields.contains(field)) {
                throw new ServerProtocolException(ServerProtocolErrorTypes.UNEXPECTED_FIELD, "Unexpected data field: " + field);
            }
        }
    }

    /**
     * This method validates individual integers within a JsonArray instead of a JsonObject, as validateIntegerFieldWithinDataField()
     * currently do.
     * @param element
     * @param minValue
     * @param maxValue
     * @return
     * @throws ServerProtocolException
     */
    private int validateIntegerElement(JsonElement element, int minValue, int maxValue) throws ServerProtocolException {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_INTEGER_FIELD);
        }

        int value;
        try {
            value = element.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_INTEGER_FIELD, e);
        }
        if (value < minValue || value > maxValue) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE);
        }
        return value;
    }

    private int[][] validateFrames(JsonObject data, int numberOfChannels) throws ServerProtocolException {
        if (!data.has("frames") || !data.get("frames").isJsonArray()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_DATA_STRUCTURE);
        }

        JsonArray framesArray = data.getAsJsonArray("frames");
        if (framesArray.size() != FRAMES_PER_BLOCK) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Invalid number of frames");
        }

        int[][] frames = new int[FRAMES_PER_BLOCK][numberOfChannels];
        for (int i = 0; i < FRAMES_PER_BLOCK; i++) {
            if (!framesArray.get(i).isJsonArray()) {
                throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_DATA_STRUCTURE);
            }

            JsonArray frame = framesArray.get(i).getAsJsonArray();
            if (frame.size() != numberOfChannels) {
                throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Invalid number of channels in frame");
            }

            for (int j = 0; j < numberOfChannels; j++) {
                frames[i][j] = validateIntegerElement(frame.get(j), 0, MAX_SAMPLE_VALUE);
            }
        }
        return frames;
    }

}