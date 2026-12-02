
package server.infrastructure.protocol;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import server.exceptions.InvalidInputException;
import server.model.*;
import server.model.enums.DoctorSpecialty;
import server.model.enums.Gender;
import server.model.enums.MonitoringState;
import server.model.enums.Role;
import server.model.enums.SignalMeasured;
import server.InputValidator;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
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

    // Response Actions of the patient application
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

    // Response Actions of the doctor application
    public static final String DOCTOR_REGISTRATION = "DOCTOR_REGISTRATION";
    public static final String DOCTOR_LOGIN = "DOCTOR_LOGIN";
    public static final String GET_ASSIGNED_PATIENTS = "GET_ASSIGNED_PATIENTS";
    public static final String GET_PATIENT_SIGNS_AND_SYMPTOMS = "GET_PATIENT_SIGNS_AND_SYMPTOMS";
    public static final String GET_PATIENT_MONITORING_SESSIONS = "GET_PATIENT_MONITORING_SESSIONS";
    public static final String GET_MONITORING_SIGNAL = "GET_MONITORING_SIGNAL";
    public static final String SUBMIT_FEEDBACK = "SUBMIT_FEEDBACK";

    /** Used in an ERROR response when the action of the request could not be read at all */
    public static final String UNKNOWN_ACTION = "UNKNOWN";

    private static final Set<String> KNOWN_ACTIONS = Set.of(USER_REGISTRATION, CLIENT_REGISTRATION, LOGIN,
            SUBMIT_SIGNS_AND_SYMPTOMS, SUBMIT_MONITORING, SUBMIT_MONITORING_SESSION, GET_MONITORING_SESSIONS,
            GET_DOCTORS, CHOOSE_DOCTOR, UPDATE_PATIENT_INFO, GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES,
            DOCTOR_REGISTRATION, DOCTOR_LOGIN, GET_ASSIGNED_PATIENTS, GET_PATIENT_SIGNS_AND_SYMPTOMS,
            GET_PATIENT_MONITORING_SESSIONS, GET_MONITORING_SIGNAL, SUBMIT_FEEDBACK);

    // Status of a response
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

    /** Longest comment that a doctor can write about one monitoring session */
    public static final int MAX_FEEDBACK_LENGTH = 2000;

    /** The patient application can never create this username: it is the administrator of the server */
    private static final String RESERVED_ADMIN_USERNAME = "admin";

    private final Gson gson;

    /**
     * A request after checking its common fields: the action and its "data" object.
     */
    public record ClientRequest(String action, JsonObject data) {
    }

    /** Content of a LOGIN request */
    public record LoginRequest(String username, String password) {
    }

    /** Content of a CHOOSE_DOCTOR request */
    public record ChooseDoctorRequest(int patientID, int doctorID) {
    }

    /** Content of an UPDATE_PATIENT_INFO request (gender and doctor are not sent, so they do not change) */
    public record UpdatePatientInfoRequest(int patientID, String name, String surname, String email,
                                           String phoneNumber, LocalDate dateOfBirth) {
    }

    /** Content of a DOCTOR_REGISTRATION request: the account (role DOCTOR) and the data of the doctor */
    public record DoctorRegistrationRequest(User user, String name, String surname, String email,
                                            DoctorSpecialty doctorSpecialty, Gender gender) {
    }

    /** Content of a GET_MONITORING_SIGNAL request: which signal (ECG or EMG) of which session */
    public record SignalRequest(int monitoringSessionID, SignalMeasured signal) {
    }

    /** Content of a SUBMIT_FEEDBACK request: the comment of the doctor about one session */
    public record FeedbackRequest(int monitoringSessionID, String feedback) {
    }

    /**
     * "data" of a GET_MONITORING_SIGNAL response: the raw values of one signal (one per sample) and the sampling
     * frequency, which the doctor application needs to draw the time axis (sample n is at n / 100 seconds).
     */
    public record SignalData(int monitoringSessionID, SignalMeasured signal, int samplingFrequency, int[] values) {
    }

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


    // reading the common part of a request

    /**
     * Checks the common fields of a request and returns its action and its data.
     * The request must have exactly the fields type, action and data; type must be REQUEST, the action must be
     * one of the known actions (patient or doctor) and data must be a JSON object (it can be empty, as in GET_DOCTORS).
     *
     * @param json one line received from the client
     * @return the action and the data object of the request
     * @throws ServerProtocolException if the line is not a valid request
     */
    public ClientRequest parseRequest(String json) throws ServerProtocolException {
        if (json == null || json.isBlank()) {
            throw new ServerProtocolException("The message is empty");
        }

        JsonObject request;
        try {
            JsonElement element = JsonParser.parseString(json);
            if (!element.isJsonObject()) {
                throw new ServerProtocolException("The message must be a JSON object");
            }
            request = element.getAsJsonObject();
        } catch (JsonParseException e) { // JsonSyntaxException is a subclass of JsonParseException
            throw new ServerProtocolException("The message is not valid JSON", e);
        }

        // A request has only these three fields (the same rule as the patient application uses for responses)
        for (String key : request.keySet()) {
            if (!"type".equals(key) && !"action".equals(key) && !"data".equals(key)) {
                throw new ServerProtocolException("Unexpected field in the request: " + key);
            }
        }

        String type = requireText(request, "type");
        if (!REQUEST.equals(type)) {
            throw new ServerProtocolException("The type of a client message must be " + REQUEST);
        }

        String action = requireText(request, "action");
        if (!KNOWN_ACTIONS.contains(action)) {
            throw new ServerProtocolException("Unknown action: " + action);
        }

        if (!request.has("data") || !request.get("data").isJsonObject()) {
            throw new ServerProtocolException("The field data must be a JSON object");
        }
        return new ClientRequest(action, request.getAsJsonObject("data"));
    }

    /**
     * Reads only the action of a message, without throwing exceptions. It is used to build the ERROR response of
     * a message that could not be parsed, so that the client receives the same action it sent.
     * @param json one line received from the client
     * @return the action, or UNKNOWN_ACTION if it cannot be read
     */
    public String readActionOrUnknown(String json) {
        try {
            JsonElement element = JsonParser.parseString(json);
            if (element.isJsonObject()) {
                JsonElement action = element.getAsJsonObject().get("action");
                if (action != null && action.isJsonPrimitive() && action.getAsJsonPrimitive().isString()) {
                    return action.getAsString();
                }
            }
        } catch (RuntimeException e) {
            // The message is not readable JSON: we cannot know its action
        }
        return UNKNOWN_ACTION;
    }

    /**
     * Reads only data.blockIndex of a SUBMIT_MONITORING message, without throwing exceptions.
     * PatientProtocol needs a block index between 0 and 59 in every SUBMIT_MONITORING ERROR response.
     *
     * @param json one line received from the client
     * @return the block index, or 0 if it cannot be read or is out of range
     */
    public int readBlockIndexOrZero(String json) {
        try {
            JsonObject data = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("data");
            int blockIndex = data.get("blockIndex").getAsBigDecimal().intValueExact();
            if (blockIndex >= 0 && blockIndex < TOTAL_BLOCKS) {
                return blockIndex;
            }
        } catch (RuntimeException e) {
            // Not readable: the client will see that block 0 failed
        }
        return 0;
    }

    // Reading the "data" of each action

    /**
     * USER_REGISTRATION: data is a User {username, password, role}. The userID is given by the database,
     * so the client must not send one. Only PATIENT accounts can be created from the patient application.
     */
    public User parseUserRegistration(JsonObject data) throws ServerProtocolException, InvalidInputException {
        rejectIdFromClient(data, "userID");
        String username = requireText(data, "username").trim();
        String password = requireText(data, "password"); // not trimmed: spaces can be part of a password
        String role = requireText(data, "role");

        if (!Role.PATIENT.name().equals(role)) {
            throw new ServerProtocolException("The patient application can only create PATIENT accounts");
        }
        if (RESERVED_ADMIN_USERNAME.equalsIgnoreCase(username)) {
            throw new InvalidInputException("username", "this username is reserved, please choose another one");
        }
        InputValidator.checkUsername(username);              // 3-30 letters, digits, '.', '_' or '-'
        InputValidator.checkPassword("password", password);  // at least 8 characters
        return new User(username, password, Role.PATIENT);
    }

    /**
     * CLIENT_REGISTRATION: data is a Patient. The patientID is the userID returned by USER_REGISTRATION.
     * assignedDoctorID and monitoringSessionList are ignored: a new patient has no doctor and no sessions yet.
     * The Patient constructor checks the date of birth and the phone number again on the server.
     */
    public Patient parseClientRegistration(JsonObject data) throws ServerProtocolException, InvalidInputException {
        int patientID = requireInt(data, "patientID", 1, Integer.MAX_VALUE);
        String name = InputValidator.checkName("name", requireText(data, "name"));
        String surname = InputValidator.checkName("surname", requireText(data, "surname"));
        String email = InputValidator.checkEmail(requireText(data, "email"));
        LocalDate dateOfBirth = requireDate(data, "dateOfBirth");
        String phoneNumber = requireText(data, "phoneNumber").trim();
        Gender gender = requireEnum(data, "gender", Gender.class);
        return new Patient(patientID, name, surname, email, dateOfBirth, phoneNumber, gender);
    }

    /** LOGIN: data is {username, password} */
    public LoginRequest parseLogin(JsonObject data) throws ServerProtocolException {
        return new LoginRequest(requireText(data, "username").trim(), requireText(data, "password"));
    }

    /**
     * SUBMIT_SIGNS_AND_SYMPTOMS: data is a SignsAndSymptoms questionnaire. The 4 yes/no answers must be booleans
     * and the 4 levels must be between 1 and 5 (the same CHECK as in the database table).
     */
    public SignsAndSymptoms parseSignsAndSymptoms(JsonObject data) throws ServerProtocolException {
        rejectIdFromClient(data, "signsAndSymptomsID");
        int patientID = requireInt(data, "patientID", 1, Integer.MAX_VALUE);
        boolean hasMotorTics = requireBoolean(data, "hasMotorTics");
        boolean hasVocalTics = requireBoolean(data, "hasVocalTics");
        int ticSeverityLevel = requireInt(data, "ticSeverityLevel", 1, 5);
        boolean hasMuscleTension = requireBoolean(data, "hasMuscleTension");
        boolean hasPremonitoryUrge = requireBoolean(data, "hasPremonitoryUrge");
        int stressLevel = requireInt(data, "stressLevel", 1, 5);
        int fatigueLevel = requireInt(data, "fatigueLevel", 1, 5);
        int dailyLifeInterferenceLevel = requireInt(data, "dailyLifeInterferenceLevel", 1, 5);
        return new SignsAndSymptoms(patientID, hasMotorTics, hasVocalTics, ticSeverityLevel, hasMuscleTension,
                hasPremonitoryUrge, stressLevel, fatigueLevel, dailyLifeInterferenceLevel);
    }

    /**
     * SUBMIT_MONITORING_SESSION: data is a MonitoringSession. The patient app records first and then saves the
     * session, so the start and end times are known and the state is PENDING_SUBMISSION (the signal blocks come next).
     */
    public MonitoringSession parseMonitoringSession(JsonObject data) throws ServerProtocolException {
        rejectIdFromClient(data, "monitoringSessionID");
        int patientID = requireInt(data, "patientID", 1, Integer.MAX_VALUE);
        int signsAndSymptomsID = requireInt(data, "signsAndSymptomsID", 1, Integer.MAX_VALUE);
        LocalDateTime startTime = requireDateTime(data, "startTime");
        LocalDateTime endTime = requireDateTime(data, "endTime");
        MonitoringState monitoringState = requireEnum(data, "monitoringState", MonitoringState.class);
        SignalMeasured signalMeasured = requireEnum(data, "signalMeasured", SignalMeasured.class);

        if (endTime.isBefore(startTime)) {
            throw new ServerProtocolException("The end time of the monitoring cannot be before its start time");
        }
        if (monitoringState != MonitoringState.PENDING_SUBMISSION) {
            throw new ServerProtocolException("A new monitoring session must be in state " + MonitoringState.PENDING_SUBMISSION);
        }
        if (signalMeasured == SignalMeasured.NONE) {
            throw new ServerProtocolException("The signal measured must be ECG, EMG or BOTH");
        }

        MonitoringSession monitoringSession = new MonitoringSession(patientID, signsAndSymptomsID);
        monitoringSession.setStartTime(startTime);
        monitoringSession.setEndTime(endTime);
        monitoringSession.setMonitoringState(monitoringState);
        monitoringSession.setSignalMeasured(signalMeasured);
        return monitoringSession;
    }

    /**
     * SUBMIT_MONITORING: data is one block of the recording:
     * {monitoringSessionID, samplingFrequency: 100, channelsToAcquire: [0] | [1] | [0,1], blockIndex: 0-59,
     * totalBlocks: 60, frames: [[v], [v], ...] (1000 frames, one value per channel, each value 0-1023)}
     */
    public MonitoringBlock parseMonitoringBlock(JsonObject data) throws ServerProtocolException {
        int monitoringSessionID = requireInt(data, "monitoringSessionID", 1, Integer.MAX_VALUE);
        int samplingFrequency = requireInt(data, "samplingFrequency", 1, Integer.MAX_VALUE);
        if (samplingFrequency != SAMPLING_FREQUENCY) {
            throw new ServerProtocolException("The sampling frequency must be " + SAMPLING_FREQUENCY + " Hz");
        }
        int[] channels = requireChannels(data);
        int blockIndex = requireInt(data, "blockIndex", 0, TOTAL_BLOCKS - 1);
        int totalBlocks = requireInt(data, "totalBlocks", 1, Integer.MAX_VALUE);
        if (totalBlocks != TOTAL_BLOCKS) {
            throw new ServerProtocolException("A recording must have exactly " + TOTAL_BLOCKS + " blocks");
        }

        JsonArray framesArray = requireArray(data, "frames");
        if (framesArray.size() != FRAMES_PER_BLOCK) {
            throw new ServerProtocolException("Each block must have exactly " + FRAMES_PER_BLOCK + " frames");
        }
        int[][] frames = new int[FRAMES_PER_BLOCK][channels.length];
        for (int frameIndex = 0; frameIndex < FRAMES_PER_BLOCK; frameIndex++) {
            JsonElement frame = framesArray.get(frameIndex);
            if (!frame.isJsonArray() || frame.getAsJsonArray().size() != channels.length) {
                throw new ServerProtocolException("Frame " + frameIndex + " must have one value for each channel");
            }
            for (int channelIndex = 0; channelIndex < channels.length; channelIndex++) {
                frames[frameIndex][channelIndex] = toIntInRange(frame.getAsJsonArray().get(channelIndex),
                        "frames", 0, MAX_SAMPLE_VALUE);
            }
        }
        return new MonitoringBlock(monitoringSessionID, channels, blockIndex, frames);
    }

    /**
     * GET_MONITORING_SESSIONS and GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES (patient), GET_PATIENT_SIGNS_AND_SYMPTOMS and
     * GET_PATIENT_MONITORING_SESSIONS (doctor): data is {patientID}
     */
    public int parsePatientID(JsonObject data) throws ServerProtocolException {
        return requireInt(data, "patientID", 1, Integer.MAX_VALUE);
    }

    /** CHOOSE_DOCTOR: data is {patientID, doctorID} */
    public ChooseDoctorRequest parseChooseDoctor(JsonObject data) throws ServerProtocolException {
        return new ChooseDoctorRequest(requireInt(data, "patientID", 1, Integer.MAX_VALUE),
                requireInt(data, "doctorID", 1, Integer.MAX_VALUE));
    }

    /** UPDATE_PATIENT_INFO: data is {patientID, name, surname, email, phoneNumber, dateOfBirth} */
    public UpdatePatientInfoRequest parseUpdatePatientInfo(JsonObject data) throws ServerProtocolException, InvalidInputException {
        int patientID = requireInt(data, "patientID", 1, Integer.MAX_VALUE);
        String name = InputValidator.checkName("name", requireText(data, "name"));
        String surname = InputValidator.checkName("surname", requireText(data, "surname"));
        String email = InputValidator.checkEmail(requireText(data, "email"));
        String phoneNumber = requireText(data, "phoneNumber").trim();
        LocalDate dateOfBirth = requireDate(data, "dateOfBirth");
        return new UpdatePatientInfoRequest(patientID, name, surname, email, phoneNumber, dateOfBirth);
    }

    // Reading the "data" of the doctor actions

    /**
     * DOCTOR_REGISTRATION: data is {username, password, name, surname, email, doctorSpecialty, gender}.
     * The account and the doctor profile are created in one step, and the doctorID is given by the database, so the
     * client must not send one. The same rules as for patients: username 3-30 characters, password of at least
     * 8 characters, the username "admin" is reserved.
     */
    public DoctorRegistrationRequest parseDoctorRegistration(JsonObject data) throws ServerProtocolException, InvalidInputException {
        rejectIdFromClient(data, "doctorID");
        String username = requireText(data, "username").trim();
        String password = requireText(data, "password"); // not trimmed: spaces can be part of a password
        if (RESERVED_ADMIN_USERNAME.equalsIgnoreCase(username)) {
            throw new InvalidInputException("username", "this username is reserved, please choose another one");
        }
        InputValidator.checkUsername(username);
        InputValidator.checkPassword("password", password);
        String name = InputValidator.checkName("name", requireText(data, "name"));
        String surname = InputValidator.checkName("surname", requireText(data, "surname"));
        String email = InputValidator.checkEmail(requireText(data, "email"));
        DoctorSpecialty doctorSpecialty = requireEnum(data, "doctorSpecialty", DoctorSpecialty.class);
        Gender gender = requireEnum(data, "gender", Gender.class);
        return new DoctorRegistrationRequest(new User(username, password, Role.DOCTOR), name, surname, email,
                doctorSpecialty, gender);
    }

    /** GET_MONITORING_SIGNAL: data is {monitoringSessionID, signal}, where signal is "ECG" or "EMG" */
    public SignalRequest parseSignalRequest(JsonObject data) throws ServerProtocolException {
        int monitoringSessionID = requireInt(data, "monitoringSessionID", 1, Integer.MAX_VALUE);
        SignalMeasured signal = requireEnum(data, "signal", SignalMeasured.class);
        if (signal != SignalMeasured.ECG && signal != SignalMeasured.EMG) {
            throw new ServerProtocolException("The signal must be ECG or EMG");
        }
        return new SignalRequest(monitoringSessionID, signal);
    }

    /** SUBMIT_FEEDBACK: data is {monitoringSessionID, feedback}; the feedback has 1 to 2000 characters */
    public FeedbackRequest parseFeedback(JsonObject data) throws ServerProtocolException {
        int monitoringSessionID = requireInt(data, "monitoringSessionID", 1, Integer.MAX_VALUE);
        String feedback = requireText(data, "feedback").trim(); // requireText already rejects an empty text
        if (feedback.length() > MAX_FEEDBACK_LENGTH) {
            throw new ServerProtocolException("The feedback can have at most " + MAX_FEEDBACK_LENGTH + " characters");
        }
        return new FeedbackRequest(monitoringSessionID, feedback);
    }

    // 3. Building the responses

    /** OK response without data (CLIENT_REGISTRATION, CHOOSE_DOCTOR, UPDATE_PATIENT_INFO, SUBMIT_MONITORING) */
    public String okResponse(String action) {
        return buildResponse(action, OK, null, null);
    }

    /**
     * OK response whose data is one ID, for example {"userID": 7} or {"monitoringSessionID": 3}
     * @param idFieldName name of the field, the same name that PatientProtocol reads
     */
    public String okResponseWithID(String action, String idFieldName, int id) {
        JsonObject data = new JsonObject();
        data.addProperty(idFieldName, id);
        return buildResponse(action, OK, data, null);
    }

    /**
     * OK response whose data is an object or a list converted by Gson: a Patient (LOGIN), a List of Doctor,
     * MonitoringSession or SignsAndSymptoms. Gson uses the field names of the classes, which are the same as in
     * the patient application.
     */
    public String okResponseWithObject(String action, Object dataObject) {
        return buildResponse(action, OK, gson.toJsonTree(dataObject), null);
    }

    /**
     * OK response of GET_MONITORING_SIGNAL: {monitoringSessionID, signal, samplingFrequency, values: [...]}.
     * A complete signal has 60,000 values, so this line is long (about 250 KB), but it is still one JSON line.
     */
    public String okSignalResponse(int monitoringSessionID, SignalMeasured signal, int[] values) {
        return okResponseWithObject(GET_MONITORING_SIGNAL,
                new SignalData(monitoringSessionID, signal, SAMPLING_FREQUENCY, values));
    }

    /** ERROR response with an explanation in "info" that the patient application shows to the user */
    public String errorResponse(String action, String info) {
        return buildResponse(action, ERROR, null, info);
    }

    /**
     * ERROR response of SUBMIT_MONITORING: PatientProtocol requires data {"blockIndex": i} to know which block failed.
     */
    public String monitoringBlockErrorResponse(int blockIndex, String info) {
        JsonObject data = new JsonObject();
        data.addProperty("blockIndex", blockIndex);
        return buildResponse(SUBMIT_MONITORING, ERROR, data, info);
    }

    /**
     * Builds the common structure of every response. Only the five fields that PatientProtocol accepts are used:
     * type, action, status, data (optional) and info (optional). Any other field would be rejected by the client.
     */
    private String buildResponse(String action, String status, JsonElement data, String info) {
        JsonObject response = new JsonObject();
        response.addProperty("type", RESPONSE);
        response.addProperty("action", action == null ? UNKNOWN_ACTION : action);
        response.addProperty("status", status);
        if (data != null && !data.isJsonNull()) {
            response.add("data", data);
        }
        if (ERROR.equals(status)) {
            response.addProperty("info", (info == null || info.isBlank()) ? "Unknown server error" : info);
        } else if (info != null && !info.isBlank()) {
            response.addProperty("info", info);
        }
        return gson.toJson(response); // one line: Gson escapes any line break inside the texts as \n
    }

    // 4. Private helpers that check one field (the same idea as the validate methods of PatientProtocol)

    /** IDs are given by the database: a new object sent by the client must not have one */
    private static void rejectIdFromClient(JsonObject data, String field) throws ServerProtocolException {
        if (data.has(field) && !data.get(field).isJsonNull()) {
            throw new ServerProtocolException("The field " + field + " is given by the server and must not be sent");
        }
    }

    private static String requireText(JsonObject object, String field) throws ServerProtocolException {
        JsonElement value = object.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new ServerProtocolException("The field " + field + " must be a text");
        }
        String text = value.getAsString();
        if (text.isBlank()) {
            throw new ServerProtocolException("The field " + field + " cannot be empty");
        }
        return text;
    }

    private static int requireInt(JsonObject object, String field, int min, int max) throws ServerProtocolException {
        JsonElement value = object.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new ServerProtocolException("The field " + field + " must be a whole number");
        }
        return toIntInRange(value, field, min, max);
    }

    private static int toIntInRange(JsonElement value, String field, int min, int max) throws ServerProtocolException {
        int number;
        try {
            // intValueExact() fails with 2.5 or with numbers that do not fit in an int, instead of rounding them
            number = value.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException | UnsupportedOperationException | IllegalStateException e) {
            throw new ServerProtocolException("The field " + field + " must be a whole number", e);
        }
        if (number < min || number > max) {
            String range = (max == Integer.MAX_VALUE) ? "at least " + min : "between " + min + " and " + max;
            throw new ServerProtocolException("The field " + field + " must be " + range);
        }
        return number;
    }

    private static boolean requireBoolean(JsonObject object, String field) throws ServerProtocolException {
        JsonElement value = object.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new ServerProtocolException("The field " + field + " must be true or false");
        }
        return value.getAsBoolean();
    }

    private static LocalDate requireDate(JsonObject object, String field) throws ServerProtocolException {
        String text = requireText(object, field);
        try {
            return LocalDate.parse(text); // format yyyy-MM-dd
        } catch (DateTimeParseException e) {
            throw new ServerProtocolException("The field " + field + " must be a date like 2004-03-15", e);
        }
    }

    private static LocalDateTime requireDateTime(JsonObject object, String field) throws ServerProtocolException {
        String text = requireText(object, field);
        try {
            return LocalDateTime.parse(text); // format yyyy-MM-ddTHH:mm:ss
        } catch (DateTimeParseException e) {
            throw new ServerProtocolException("The field " + field + " must be a date and time like 2026-11-29T10:15:30", e);
        }
    }

    private static <E extends Enum<E>> E requireEnum(JsonObject object, String field, Class<E> enumType)
            throws ServerProtocolException {
        String text = requireText(object, field);
        try {
            return Enum.valueOf(enumType, text);
        } catch (IllegalArgumentException e) {
            throw new ServerProtocolException("The field " + field + " has an unknown value: " + text);
        }
    }

    private static JsonArray requireArray(JsonObject object, String field) throws ServerProtocolException {
        JsonElement value = object.get(field);
        if (value == null || !value.isJsonArray()) {
            throw new ServerProtocolException("The field " + field + " must be a JSON array");
        }
        return value.getAsJsonArray();
    }

    /** channelsToAcquire must be [0], [1] or [0, 1] (one or two channels, ascending, no repetitions) */
    private static int[] requireChannels(JsonObject data) throws ServerProtocolException {
        JsonArray array = requireArray(data, "channelsToAcquire");
        if (array.size() < 1 || array.size() > 2) {
            throw new ServerProtocolException("One or two channels must be sent");
        }
        int[] channels = new int[array.size()];
        for (int i = 0; i < channels.length; i++) {
            channels[i] = toIntInRange(array.get(i), "channelsToAcquire", EMG_CHANNEL, ECG_CHANNEL);
        }
        if (channels.length == 2 && channels[0] >= channels[1]) {
            throw new ServerProtocolException("The channels must be in ascending order: [0, 1]");
        }
        return channels;
    }
}