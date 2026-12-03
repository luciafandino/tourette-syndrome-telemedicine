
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
import server.model.enums.DoctorSpecialty;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * This class is responsible for processing JSON requests received from the patient and doctor applications and converting
 * server responses into JSON.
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

    // Doctor constants
    public static final int MAX_FEEDBACK_LENGTH = 2000; // longest comment that a doctor can write about one monitoring session

    private final Gson gson;

    /**
     * Constructor that initializes Gson with support for LocalDate and LocalDateTime though custom TypeAdapters.
     * Since Gson does not provide built-in serialization support for LocalDateTime.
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
     * This method serves to indicate the server which action is being requested by a client.
     * @param json JSON-format string received from the client
     * @return the action requested by the client
     * @throws ServerProtocolException if the JSON request is malformed or its common fields are invalid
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


    /**
     * Processes from JSON a user registration request containing the User to be registered.
     * @param json JSON-format string representing the USer to be registered
     * @return the user without an assigned ID
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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

    /**
     * Converts to JSON a successful user registration response.
     * @param userID the ID assigned to the user which requested registration
     * @return JSON-format user registration response
     */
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

    /**
     * Processes from JSON a client registration request containing the personal information of the new client.
     * @param json JSON-format string containing the patient's personal information
     * @return a Patient containing the validated registration information
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     * @throws InvalidInputException if the personal information violates the Patient model requirements
     */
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

    /**
     * Converts to JSON a client registration response indicating wether the personal information of the patient was successfully
     * registered.
     * @param successful true if registration was successful, false otherwise
     * @return the JSON-format response with status OK or ERROR
     */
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

    /**
     * Processes from JSON a login request containing authentication credentials of a Patient.
     * @param json JSON-format string received from the patient application
     * @return a patient user
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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

    /**
     * Converts to JSON a successful login response containing the information of the authenticated patient.
     * @param patient the authenticated patient
     * @return the JSON-format response containing the patient information
     * @throws NullPointerException if patient is null
     */
    public String toJsonLogin(Patient patient) {
        Objects.requireNonNull(patient);
        JsonObject response = buildJsonResponse(LOGIN, OK);
        response.add("data", gson.toJsonTree(patient));
        return gson.toJson(response);
    }

    /**
     * Processes from JSON a submit signs and symptoms request containing the answers provided by a patient in the
     * signs and symptoms questionnaire.
     * @param json JSON-format string received from the patient application
     * @return the validated questionnaire
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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

    /**
     * Converts to JSON a submit signs and symptoms response containing the corresponding ID generated for the submitted
     * questionnaire.
     * @param signsAndSymptomsID the questionnaire ID generated by the database
     * @return the JSON-format response containing the questionnaire ID
     * @throws IllegalArgumentException if the questionnaire ID is not positive
     */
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

    /**
     * Processes from JSON a submit monitoring session request containing the metadata of a monitoring session.
     * @param json JSON-format string received from the patient application
     * @return the monitoring session with the validated metadata
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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

    /**
     * Converts to JSON a submit monitoring session response containing the ID generated for the submitted monitoring session.
     * @param monitoringSessionID the monitoring session ID generated by the database
     * @return the JSON-format response
     * @throws IllegalArgumentException if the monitoring session ID is not positive
     */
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

    /**
     * Converts to JSON a submit monitoring response indicating whether an individual monitoring block was successfully
     * submitted.
     * @param submissionResult -1 if the submission was successful, or the index of the failed block otherwise
     * @return the JSON-format response
     * @throws IllegalArgumentException if the submission result is outside the permitted range
     */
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

    /**
     * Processes from JSON a submit monitoring request containing an individual block of physiological samples.
     * @param json JSON-format string received from the patient application
     * @return a monitoring block containing the validated physiological samples and metadata
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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

    /**
     * Processes from JSON a get monitoring sessions request and extracts the ID of the patient whose monitoring sessions
     * are requested.
     * @param json JSON-format string received from the patient application
     * @return the validated patient's ID
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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

    /**
     * Converts to JSON the successful get monitoring sessions response containing the monitoring sessions retrieved for
     * a patient.
     * @param monitoringSessions the list of monitoring sessions retrieved for the patient
     * @return the JSON-format response containing the monitoring sessions
     * @throws NullPointerException if the monitoring session received as parameter is null
     */
    public String toJsonGetMonitoringSessions(List<MonitoringSession> monitoringSessions) {
        Objects.requireNonNull(monitoringSessions);
        JsonObject response = buildJsonResponse(GET_MONITORING_SESSIONS, OK);
        response.add("data", gson.toJsonTree(monitoringSessions));
        return gson.toJson(response);
    }

    /**
     * Converts to JSON a successful get doctors response containing the doctors.
     * @param doctors the list of doctors available for patient assignment
     * @return the JSON-format response containing the list of doctors
     * @throws NullPointerException if doctors is null
     */
    public String toJsonGetDoctors(List<Doctor> doctors) {
        Objects.requireNonNull(doctors);
        JsonObject response = buildJsonResponse(GET_DOCTORS, OK);
        response.add("data", gson.toJsonTree(doctors));
        return gson.toJson(response);
    }

    /**
     * Validates a get doctors request
     * @param json empty JSON object because no additional parameters are required to retrieve the available doctors.
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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


    /**
     * Processes from JSON a choose doctor request containing the patient ID and the ID of the doctor selected by the patient.
     * @param json JSON-format string containing the patient ID and the ID of the doctor selected by the patient
     * @return an integer array containing the patient ID at index 0 and the selected doctor ID at index 1
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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

    /**
     * Converts to JSON a choose doctor response indicating whether the selected doctor was successfully assigned to the patient.
     * @param successful true if the assignment was successful, false otherwise
     * @return the JSON-format response with status OK or ERROR
     */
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


    /**
     * Processes from JSON an update patient info request and reconstructs a Patient using the updated personal information
     * and the existing patient data.
     * Only the name name, surname, email, phone number and date of birth can be updated through this request.
     * @param json JSON-format string received from the patient application
     * @param existingPatient the existing patient retrieved by the server
     * @return a patient containing the updated personal information
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     * @throws InvalidInputException if the updated information violates the Patient model requirements
     * @throws NullPointerException if the existent patient received as parameter is null
     */
    public Patient fromJsonUpdatePatientInfo(String json, Patient existingPatient) throws ServerProtocolException, InvalidInputException {
        // IT IS THE RESPONSIBILITY OF THE PATIENT SERVICE TO RETRIEVE THE AUTHENTICATED PATIENT'S CURRENT INFO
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

    /**
     * Converts to JSON an update patient info response indicating whether the personal information of the patient is
     * successfully updated.
     * @param successful true if the update was successful, false otherwise
     * @return the JSON-format response with status OK or ERROR
     */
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

    /**
     * Processes from JSON a get signs and symptoms questionnaire request and extracts the ID of the patient whose
     * questionnaire is requested.
     * @param json JSON-format string received from the patient application
     * @return the validated patient ID
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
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

    /**
     * Converts to JSON a successful get signs and symptoms questionnaires response containing the questionnaires retrieved
     * for a patient.
     * @param questionnaires  the list of questionnaires retrieved for the patient
     * @return the JSON-format response containing the questionnaires
     * @throws NullPointerException if the list of questionnaires passed as parameter is null
     */
    public String toJsonGetSignsAndSymptomsQuestionnaires(List<SignsAndSymptoms> questionnaires) {
        Objects.requireNonNull(questionnaires);
        JsonObject response = buildJsonResponse(GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES, OK);
        response.add("data", gson.toJsonTree(questionnaires));
        return gson.toJson(response);
    }

    /**
     * Converts to JSON a generic error response containing the action that failed and a description of the error.
     * @param action the action associated with the error
     * @param info a non-blank description of the error
     * @return the JSON-format response with status ERROR
     * @throws NullPointerException if action or info is null
     */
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

    // DOCTOR ACTIONS

    /**
     * Processes from JSON the account part of a DOCTOR_REGISTRATION request (sent by DoctorProtocol.toJsonDoctorRegistration()).
     * NOTE: the doctor sends the account AND the personal information in ONE request:
     * {username, password, name, surname, email, doctorSpecialty, gender}. This method reads the account part, and
     * fromJsonDoctorRegistrationProfile() reads the personal part.
     * @param json JSON-format string received from the doctor application
     * @return the User to be registered, with role DOCTOR (without ID, since the ID is assigned by the database)
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public User fromJsonDoctorRegistrationAccount(String json) throws ServerProtocolException {
        JsonObject data = validateDoctorRegistrationRequest(json);

        String username = data.get("username").getAsString();
        String password = data.get("password").getAsString();

        User user = new User(null, username, password, Role.DOCTOR);
        return user;
        // NOTE: the role is not sent by the doctor application: the server decides it, so nobody can register an
        //ADMIN or PATIENT account through this action
    }

    /**
     * Processes from JSON the personal part of a DOCTOR_REGISTRATION request.
     * @param json JSON-format string received from the doctor application
     * @return a Doctor with doctorID 0 (the real ID is assigned by the database) and status PENDING_APPROVAL
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public Doctor fromJsonDoctorRegistrationProfile(String json) throws ServerProtocolException {
        JsonObject data = validateDoctorRegistrationRequest(json);

        String name = data.get("name").getAsString();
        String surname = data.get("surname").getAsString();
        String email = data.get("email").getAsString();

        // Extract and validate enums
        DoctorSpecialty doctorSpecialty;
        Gender gender;

        try {
            doctorSpecialty = DoctorSpecialty.valueOf(data.get("doctorSpecialty").getAsString());
            gender = Gender.valueOf(data.get("gender").getAsString());
        } catch (IllegalArgumentException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, e);
        }

        // The 6-parameter constructor sets the status to PENDING_APPROVAL: the administrator must approve the doctor
        Doctor doctor = new Doctor(0, name, surname, email, doctorSpecialty, gender);
        return doctor;
    }

    /**
     * Converts to JSON a successful doctor registration response containing the ID generated for the registered doctor.
     * NOTE: a successful registration does not imply the administartor's approval
     * @param doctorID the generated doctor ID
     * @return the JSON-format response
     * @throws IllegalArgumentException if the doctor ID is not positive
     */
    public String toJsonDoctorRegistration(int doctorID) {
        if (doctorID <= 0) {
            throw new IllegalArgumentException("Invalid doctor ID");
        }

        JsonObject data = new JsonObject();
        data.addProperty("doctorID", doctorID);
        JsonObject response = buildJsonResponse(DOCTOR_REGISTRATION, OK);
        response.add("data", data);
        return gson.toJson(response);
    }

    /**
     * Processes from JSON the login credentials of a doctor (sent by DoctorProtocol.toJsonDoctorLogin()).
     * @param json JSON-format string received from the doctor application
     * @return a User with the username, the password and role DOCTOR
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public User fromJsonDoctorLogin(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, DOCTOR_LOGIN);

        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("username", "password"));
        validateStringFieldWithinDataField(data, "username");
        validateStringFieldWithinDataField(data, "password");
        String username = data.get("username").getAsString();
        String password = data.get("password").getAsString();

        User user = new User(username, password, Role.DOCTOR);
        return user;
    }

    /**
     * Converts to JSON a successful doctor login response containing the information of the authenticated doctor.
     * @param doctor the authenticated doctor
     * @return the JSON-format response containing the doctor information
     * @throws NullPointerException if the doctor received as parameter is null
     */
    public String toJsonDoctorLogin(Doctor doctor) {
        Objects.requireNonNull(doctor);
        JsonObject response = buildJsonResponse(DOCTOR_LOGIN, OK);
        response.add("data", gson.toJsonTree(doctor));
        return gson.toJson(response);
    }

    /**
     * Processes from JSON a GET_ASSIGNED_PATIENTS request. Its "data" must be empty, because the server already
     * knows which doctor is logged in on this connection (the same idea as fromJsonGetDoctors()).
     * @param json JSON-format string received from the doctor application
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public void fromJsonGetAssignedPatients(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, GET_ASSIGNED_PATIENTS);

        JsonObject data = request.getAsJsonObject("data");
        if (!data.keySet().isEmpty()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.UNEXPECTED_FIELD);
        }
    }

    /**
     * Converts to JSON a successful get assigned patients response containing the patients retrieved for the authenticated doctor.
     * @param patients the list of patients assigned to the authenticated doctor
     * @return the JSON-format response containing the patients
     * @throws NullPointerException if patients is null
     */
    public String toJsonGetAssignedPatients(List<Patient> patients) {
        Objects.requireNonNull(patients);
        JsonObject response = buildJsonResponse(GET_ASSIGNED_PATIENTS, OK);
        response.add("data", gson.toJsonTree(patients));
        return gson.toJson(response);
    }

    /**
     * Processes from JSON a GET_PATIENT_SIGNS_AND_SYMPTOMS request: {patientID}.
     * @param json JSON-format string received from the doctor application
     * @return the ID of the patient whose questionnaires are requested
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public int fromJsonGetPatientSignsAndSymptoms(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, GET_PATIENT_SIGNS_AND_SYMPTOMS);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID"));
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        int patientID = data.get("patientID").getAsInt();
        return patientID;
    }

    /**
     * Converts to JSON a successful get patient signs and symptoms response containing the questionnaires retrieved for
     * the requested patient.
     * @param questionnaires the list of questionnaires retrieved for the patient
     * @return the JSON-format response containing the questionnaires
     * @throws NullPointerException if list of questionnaires received as parameter is null
     */
    public String toJsonGetPatientSignsAndSymptoms(List<SignsAndSymptoms> questionnaires) {
        Objects.requireNonNull(questionnaires);
        JsonObject response = buildJsonResponse(GET_PATIENT_SIGNS_AND_SYMPTOMS, OK);
        response.add("data", gson.toJsonTree(questionnaires));
        return gson.toJson(response);
    }

    /**
     * Processes from JSON a GET_PATIENT_MONITORING_SESSIONS request: {patientID}.
     * @param json JSON-format string received from the doctor application
     * @return the ID of the patient whose monitoring sessions are requested
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public int fromJsonGetPatientMonitoringSessions(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, GET_PATIENT_MONITORING_SESSIONS);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("patientID"));
        validateIntegerFieldWithinDataField(data, "patientID", 1, Integer.MAX_VALUE);
        int patientID = data.get("patientID").getAsInt();
        return patientID;
    }

    /**
     * Converts to JSON a successful get patient monitoring sessions response containing the monitoring sessions retrieved
     * for the requested patient.
     * @param monitoringSessions the list of monitoring sessions retrieved for the patient
     * @return the JSON-format response containing the monitoring sessions
     * @throws NullPointerException if the list of monitoring sessions passed as parameter is null
     */
    public String toJsonGetPatientMonitoringSessions(List<MonitoringSession> monitoringSessions) {
        Objects.requireNonNull(monitoringSessions);
        JsonObject response = buildJsonResponse(GET_PATIENT_MONITORING_SESSIONS, OK);
        response.add("data", gson.toJsonTree(monitoringSessions));
        return gson.toJson(response);
    }

    /**
     * Processes from JSON the monitoring session ID of a GET_MONITORING_SIGNAL request: {monitoringSessionID, signal}.
     * @param json JSON-format string received from the doctor application
     * @return the ID of the monitoring session whose signal is requested
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public int fromJsonGetMonitoringSignalSessionID(String json) throws ServerProtocolException {
        JsonObject data = validateGetMonitoringSignalRequest(json);
        int monitoringSessionID = data.get("monitoringSessionID").getAsInt();
        return monitoringSessionID;
    }

    /**
     * Processes from JSON the requested signal of a GET_MONITORING_SIGNAL request.
     * @param json JSON-format string received from the doctor application
     * @return the requested signal: ECG or EMG (only one signal can be requested at a time)
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public SignalMeasured fromJsonGetMonitoringSignalType(String json) throws ServerProtocolException {
        JsonObject data = validateGetMonitoringSignalRequest(json);

        SignalMeasured signal;
        try {
            signal = SignalMeasured.valueOf(data.get("signal").getAsString());
        } catch (IllegalArgumentException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, e);
        }
        if (signal != SignalMeasured.ECG && signal != SignalMeasured.EMG) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "The signal must be ECG or EMG");
        }
        return signal;
    }

    /**
     * Converts to JSON the response to GET_MONITORING_SIGNAL: {monitoringSessionID, signal, samplingFrequency, values}.
     * NOTE: the doctor application needs the sampling frequency to draw the time axis (sample n is at n/100 seconds).
     * A complete signal has 60000 values, so this line is long, but it is still ONE JSON line.
     * @param monitoringSessionID ID of the monitoring session
     * @param signal ECG or EMG
     * @param values raw values of the signal, one per sample (0-1023)
     * @return the JSON-format response
     */
    public String toJsonGetMonitoringSignal(int monitoringSessionID, SignalMeasured signal, int[] values) {
        Objects.requireNonNull(signal);
        Objects.requireNonNull(values);

        if (monitoringSessionID <= 0) {
            throw new IllegalArgumentException("Invalid monitoring session ID");
        }
        if (signal != SignalMeasured.ECG && signal != SignalMeasured.EMG) {
            throw new IllegalArgumentException("The signal must be ECG or EMG");
        }

        JsonObject data = new JsonObject();
        data.addProperty("monitoringSessionID", monitoringSessionID);
        data.addProperty("signal", signal.name());
        data.addProperty("samplingFrequency", SAMPLING_FREQUENCY);
        data.add("values", gson.toJsonTree(values));
        JsonObject response = buildJsonResponse(GET_MONITORING_SIGNAL, OK);
        response.add("data", data);
        return gson.toJson(response);
    }

    /**
     * Processes from JSON the monitoring session ID of a SUBMIT_FEEDBACK request: {monitoringSessionID, feedback}.
     * @param json JSON-format string received from the doctor application
     * @return the ID of the monitoring session that the doctor is commenting on
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public int fromJsonSubmitFeedbackSessionID(String json) throws ServerProtocolException {
        JsonObject data = validateSubmitFeedbackRequest(json);
        int monitoringSessionID = data.get("monitoringSessionID").getAsInt();
        return monitoringSessionID;
    }

    /**
     * Processes from JSON the comment of a SUBMIT_FEEDBACK request.
     * @param json JSON-format string received from the doctor application
     * @return the feedback text, without spaces at the beginning and at the end (between 1 and 2000 characters)
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    public String fromJsonSubmitFeedbackText(String json) throws ServerProtocolException {
        JsonObject data = validateSubmitFeedbackRequest(json);
        String feedback = data.get("feedback").getAsString().trim();
        return feedback;
    }

    /**
     * Convert to JSON a submit feedback response indicating whether the feedback of the doctor as successfully stored.
     * @param successful true if the feedback was successfully stored, false otherwise
     * @return the JSON-format response with status OK or ERROR
     */
    public String toJsonSubmitFeedback(boolean successful) {
        String status;
        if (successful) {
            status = OK;
        } else {
            status = ERROR;
        }
        JsonObject response = buildJsonResponse(SUBMIT_FEEDBACK, status);
        return gson.toJson(response);
    }

    /**
     * Converts to JSON an unsuccessful submit monitoring response containing the index of the failed monitoring block and
     * description of the error.
     * @param blockIndex the index of the failed monitoring block (0 to 59)
     * @param info a non-blank description of the error
     * @return the JSON-format response with status ERROR
     * @throws NullPointerException if the info field received as parameter is null
     */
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

    /**
     * Constructs a JSON response containing the common response fields: type (set as RESPONSE by default), action and status.
     * @param action the action associated with the response
     * @param status the result of the requested operation, either OK or ERROR
     * @return
     */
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

    /**
     * Validates the common fields of a JSON response.
     * Verifies that the request is not null, contains the required type, action and data fields, and does not contain
     * unexpected fields.
     * @param request the JSON request to be validated
     * @throws ServerProtocolException if any common request field is missing or invalid
     */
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

    /**
     * Validates the common fields of a JSON request and verifies that its action corresponds to the expected protocol operation.
     * @param request the JSON request to be validated
     * @param expectedAction the action expected by the deserialization method
     * @throws ServerProtocolException if the common request fields are invalid or the received action doesn't match the expected action
     */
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

    /**
     * Validates a complete DOCTOR_REGISTRATION request. It is used by fromJsonDoctorRegistrationAccount() and
     * fromJsonDoctorRegistrationProfile(), so that both read a request that has been completely checked.
     * @param json JSON-format string received from the doctor application
     * @return the validated "data" field of the request
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    private JsonObject validateDoctorRegistrationRequest(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, DOCTOR_REGISTRATION);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("username", "password", "name", "surname", "email", "doctorSpecialty", "gender"));
        validateStringFieldWithinDataField(data, "username");
        validateStringFieldWithinDataField(data, "password");
        validateStringFieldWithinDataField(data, "name");
        validateStringFieldWithinDataField(data, "surname");
        validateStringFieldWithinDataField(data, "email");
        validateStringFieldWithinDataField(data, "doctorSpecialty");
        validateStringFieldWithinDataField(data, "gender");
        return data;
    }

    /**
     * Validates a complete GET_MONITORING_SIGNAL request: {monitoringSessionID, signal}.
     * @param json JSON-format string received from the doctor application
     * @return the validated "data" field of the request
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    private JsonObject validateGetMonitoringSignalRequest(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, GET_MONITORING_SIGNAL);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("monitoringSessionID", "signal"));
        validateIntegerFieldWithinDataField(data, "monitoringSessionID", 1, Integer.MAX_VALUE);
        validateStringFieldWithinDataField(data, "signal");
        return data;
    }

    /**
     * Validates a complete SUBMIT_FEEDBACK request: {monitoringSessionID, feedback}.
     * @param json JSON-format string received from the doctor application
     * @return the validated "data" field of the request
     * @throws ServerProtocolException if the request does not fulfill the established protocol
     */
    private JsonObject validateSubmitFeedbackRequest(String json) throws ServerProtocolException {
        JsonObject request;

        try {
            request = gson.fromJson(json, JsonObject.class);
        } catch (JsonSyntaxException e) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.MALFORMED_JSON, e);
        }

        validateFromJsonRequest(request, SUBMIT_FEEDBACK);
        JsonObject data = request.getAsJsonObject("data");
        validateAllowedDataFields(data, Set.of("monitoringSessionID", "feedback"));
        validateIntegerFieldWithinDataField(data, "monitoringSessionID", 1, Integer.MAX_VALUE);
        validateStringFieldWithinDataField(data, "feedback"); // this already rejects an empty (or only spaces) comment

        if (data.get("feedback").getAsString().trim().length() > MAX_FEEDBACK_LENGTH) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE,
                    "The feedback can have at most " + MAX_FEEDBACK_LENGTH + " characters");
        }
        return data;
    }


    /**
     * Checks whether an action is recognized by the server protocol.
     * This method includes all supported patient and doctor request actions.
     * @param action the action to be checked
     * @return true if the action is recognized, false otherwise
     * @throws NullPointerException if action is null
     */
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

    /**
     * Validates a required integer field within the data object of a request.
     * The field must exist and contain an exact integer within the specified inclusive range.
     * @param data the JSON object containing the field to be validated
     * @param fieldName the name of the integer field
     * @param minValue the minimum permitted integer value
     * @param maxValue the maximum permitted integer value
     * @throws ServerProtocolException if the field is missing, is not an exact integer or is outside the permitted range.
     */
    private void validateIntegerFieldWithinDataField(JsonObject data, String fieldName, int minValue, int maxValue) throws ServerProtocolException {
        if (!data.has(fieldName)) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_INTEGER_FIELD, "Missing integer field: " + fieldName);
        }
        validateIntegerElement(data.get(fieldName), minValue, maxValue);
    }

    /**
     * Validates a required string field within the data object of a request.
     * The field must exist, contain a JSON string and must not be blank.
     * @param data the JSON object containing the field to be validated
     * @param fieldName the name of the string field
     * @throws ServerProtocolException if the field is missing, is not a string or is blank
     */
    private void validateStringFieldWithinDataField(JsonObject data, String fieldName) throws ServerProtocolException {
        if (!data.has(fieldName) || !data.get(fieldName).isJsonPrimitive() || !data.get(fieldName).getAsJsonPrimitive().isString()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_STRING_FIELD, "Invalid string field: " + fieldName);
        }
        if (data.get(fieldName).getAsString().isBlank()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_FIELD_VALUE, "Empty string field: " + fieldName);
        }
    }

    /**
     * Validates a required boolean filed within the data object of a request.
     * @param data the JSON object containing the field to be validated
     * @param fieldName the name of the boolean field
     * @throws ServerProtocolException if the field is missing or is not a JSON boolean
     */
    private void validateBooleanFieldWithinDataField(JsonObject data, String fieldName) throws ServerProtocolException {
        if (!data.has(fieldName) || !data.get(fieldName).isJsonPrimitive() || !data.get(fieldName).getAsJsonPrimitive().isBoolean()) {
            throw new ServerProtocolException(ServerProtocolErrorTypes.INVALID_BOOLEAN_FIELD, "Invalid boolean field: " + fieldName);
        }
    }

    /**
     * Validates that the data object of a request contains only fields allowed for the corresponding protocol action.
     * @param data the JSON object containing the received data
     * @param allowedFields the set of field names permitted for the requested action
     * @throws ServerProtocolException if the data object contains an unexpected field
     */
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

    /**
     * Validates and extracts the physiological frames of a monitoring block.
     * The frames field must contain a JSON array with exactly FRAMES_PER_BLOCK frames, each represented by a JSON array.
     * Each frame must contain the same number of samples as acquired channels.
     * @param data the JSON object containing the physiological frames
     * @param numberOfChannels the previously validated number of acquired channels
     * @return a two-dimensional integer array containing the validated frames, where each row represents a frame and each
     * column represents an acquired channel
     * @throws ServerProtocolException if the frame structure, number of frames, number of channels or physiological samples are invalid
     */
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