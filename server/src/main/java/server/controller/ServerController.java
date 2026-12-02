package server.controller;

import com.google.gson.JsonObject;
import server.exceptions.InvalidInputException;
import server.infrastructure.protocol.ServerProtocolException;
import server.exceptions.StorageException;
import server.model.Doctor;
import server.model.MonitoringSession;
import server.model.Patient;
import server.model.SignsAndSymptoms;
import server.model.User;
import server.model.enums.AccountStatus;
import server.model.MonitoringBlock;
import server.infrastructure.logging.ServerLog;
import server.infrastructure.protocol.ServerProtocol;
import server.infrastructure.protocol.ServerProtocol.ChooseDoctorRequest;
import server.infrastructure.protocol.ServerProtocol.ClientRequest;
import server.infrastructure.protocol.ServerProtocol.DoctorRegistrationRequest;
import server.infrastructure.protocol.ServerProtocol.FeedbackRequest;
import server.infrastructure.protocol.ServerProtocol.LoginRequest;
import server.infrastructure.protocol.ServerProtocol.SignalRequest;
import server.infrastructure.protocol.ServerProtocol.UpdatePatientInfoRequest;
import server.service.AuthenticationService;
import server.service.DoctorService;
import server.service.MonitoringService;
import server.service.PatientService;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * This class is responsible for coordinating incoming network request operations.
 */
public class ServerController {

    private final ServerProtocol serverProtocol;
    private final AuthenticationService authenticationService;
    private final PatientService patientService;
    private final DoctorService doctorService;
    private final MonitoringService monitoringService;

    // State of THIS connection only
    private Integer registeredUserID = null;
    private volatile Integer loggedInPatientID = null; // volatile: the console thread reads it for the "status" command
    private volatile Integer loggedInDoctorID = null;  // volatile: the administrator window reads it every second
    private final Set<Integer> recordingsStartedHere = new HashSet<>(); // sessions whose blocks are being received
    private String clientName = "Client";

    /**
     * Constructor for ServerController class. The protocol and the services are shared by all the clients;
     * the controller itself is not.
     *
     * @param serverProtocol           converts JSON to objects and objects to JSON
     * @param authenticationService    accounts, login, patients and doctors
     * @param monitoringService writes the received signal blocks in CSV files
     */
    public ServerController(ServerProtocol serverProtocol, AuthenticationService authenticationService, PatientService patientService,
                            DoctorService doctorService, MonitoringService monitoringService) {
        this.serverProtocol = Objects.requireNonNull(serverProtocol, "The server protocol cannot be null");
        this.authenticationService = Objects.requireNonNull(authenticationService, "The authentication service cannot be null");
        this.doctorService = Objects.requireNonNull(doctorService, "The doctor service cannot be null");
        this.patientService = Objects.requireNonNull(patientService, "The patient service cannot be null");
        this.monitoringService = Objects.requireNonNull(monitoringService, "The storage service cannot be null");
    }

    /**
     * Answers one request. This is the only method that ClientHandler calls for each received line.
     * @param jsonRequest one JSON line received from the client
     * @return one JSON line to send back (OK or ERROR); never null
     */
    public String handleRequest(String jsonRequest) {
        String action = ServerProtocol.UNKNOWN_ACTION;
        try {
            ClientRequest request = serverProtocol.parseRequest(jsonRequest);
            action = request.action();
            return dispatch(request);

        } catch (ServerProtocolException | InvalidInputException e) {
            // The message, or one of its values, is not valid: the client can correct it and try again
            return error(jsonRequest, action, e.getMessage());

        } catch (IllegalArgumentException | IllegalStateException e) {
            // A rule was not fulfilled (wrong password, username already used)
            // The services also wrap database errors (StorageException) in IllegalStateException: we log the cause
            if (e.getCause() != null) {
                ServerLog.error(clientName + ": " + action + " failed because of: " + e.getCause().getMessage());
            }
            return error(jsonRequest, action, e.getMessage());

        } catch (StorageException e) {
            ServerLog.error(clientName + ": storage error in " + action + ": " + e.getMessage());
            return error(jsonRequest, action, "The server could not save the data. Please try again later");

        } catch (RuntimeException e) {
            // any unexpected error (a bug) must not kill the thread of this client
            ServerLog.error(clientName + ": unexpected error in " + action + ": " + e);
            e.printStackTrace();
            return error(jsonRequest, action, "Unexpected server error");
        }
    }

    /**
     * Called by ClientHandler when the connection is closed (normally or not). Unfinished recordings of this
     * connection are cancelled, so no incomplete file is left and the session can be sent again later.
     */
    public void connectionClosed() {
        for (int monitoringSessionID : recordingsStartedHere) {
            if (monitoringService.cancelRecordingsOfSession(monitoringSessionID)) {
                ServerLog.info(clientName + ": unfinished recording of session " + monitoringSessionID
                        + " cancelled (the client disconnected)");
            }
        }
        recordingsStartedHere.clear();
        cancelUnfinishedRegistration(); // step 1 done but step 2 never arrived: the username must not stay blocked
        loggedInPatientID = null;
        loggedInDoctorID = null;
    }

    /** @return the ID of the patient logged in on this connection, or null */
    public Integer getLoggedInPatientID() {
        return loggedInPatientID;
    }

    /** @return the ID of the doctor logged in on this connection, or null */
    public Integer getLoggedInDoctorID() {
        return loggedInDoctorID;
    }

    /** @param clientName name used in the console messages, for example "Client 3" */
    public void setClientName(String clientName) {
        this.clientName = clientName;
    }

    // dispatcher: one private method per action

    private String dispatch(ClientRequest request) throws ServerProtocolException, InvalidInputException, StorageException {
        JsonObject data = request.data();
        return switch (request.action()) {
            case ServerProtocol.USER_REGISTRATION -> handleUserRegistration(data);
            case ServerProtocol.CLIENT_REGISTRATION -> handleClientRegistration(data);
            case ServerProtocol.LOGIN -> handleLogin(data);
            case ServerProtocol.SUBMIT_SIGNS_AND_SYMPTOMS -> handleSubmitSignsAndSymptoms(data);
            case ServerProtocol.SUBMIT_MONITORING_SESSION -> handleSubmitMonitoringSession(data);
            case ServerProtocol.SUBMIT_MONITORING -> handleSubmitMonitoring(data);
            case ServerProtocol.GET_MONITORING_SESSIONS -> handleGetMonitoringSessions(data);
            case ServerProtocol.GET_DOCTORS -> handleGetDoctors();
            case ServerProtocol.CHOOSE_DOCTOR -> handleChooseDoctor(data);
            case ServerProtocol.UPDATE_PATIENT_INFO -> handleUpdatePatientInfo(data);
            case ServerProtocol.GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES -> handleGetSignsAndSymptomsQuestionnaires(data);
            // Doctor application
            case ServerProtocol.DOCTOR_REGISTRATION -> handleDoctorRegistration(data);
            case ServerProtocol.DOCTOR_LOGIN -> handleDoctorLogin(data);
            case ServerProtocol.GET_ASSIGNED_PATIENTS -> handleGetAssignedPatients();
            case ServerProtocol.GET_PATIENT_SIGNS_AND_SYMPTOMS -> handleGetPatientSignsAndSymptoms(data);
            case ServerProtocol.GET_PATIENT_MONITORING_SESSIONS -> handleGetPatientMonitoringSessions(data);
            case ServerProtocol.GET_MONITORING_SIGNAL -> handleGetMonitoringSignal(data);
            case ServerProtocol.SUBMIT_FEEDBACK -> handleSubmitFeedback(data);
            default -> throw new ServerProtocolException("Unknown action: " + request.action());
        };
    }

    /** Step 1 of the registration: creates the account (username + hashed password) and returns its userID */
    private String handleUserRegistration(JsonObject data) throws ServerProtocolException, InvalidInputException {
        User user = serverProtocol.parseUserRegistration(data);
        // The patient went back from step 2 and did step 1 again: the previous unfinished account is replaced
        cancelUnfinishedRegistration();
        int userID = authenticationService.registerUser(user); // IllegalArgumentException if the username is used
        registeredUserID = userID; // only this connection can now complete the registration of this account
        ServerLog.info(clientName + ": USER_REGISTRATION OK (new user " + userID + ")");
        return serverProtocol.okResponseWithID(ServerProtocol.USER_REGISTRATION, "userID", userID);
    }

    /** Step 2 of the registration: stores the personal data of the account created in step 1 */
    private String handleClientRegistration(JsonObject data) throws ServerProtocolException, InvalidInputException {
        Patient patient = serverProtocol.parseClientRegistration(data);
        if (registeredUserID == null || patient.getPatientID() != registeredUserID) {
            throw new IllegalStateException("Please create the account first (step 1 of the registration)");
        }
        authenticationService.registerPatient(patient);
        registeredUserID = null; // the registration is finished
        ServerLog.info(clientName + ": CLIENT_REGISTRATION OK (patient " + patient.getPatientID() + ")");
        return serverProtocol.okResponse(ServerProtocol.CLIENT_REGISTRATION);
    }

    /** Checks username and password (PBKDF2 hash) and returns the Patient with its monitoring sessions */
    private String handleLogin(JsonObject data) throws ServerProtocolException {
        LoginRequest login = serverProtocol.parseLogin(data);
        loggedInPatientID = null; // a failed login also closes the previous session of this connection
        loggedInDoctorID = null;
        Patient patient = authenticationService.loginPatient(login.username(), login.password());
        if (patient == null) {
            throw new IllegalStateException("The registration of this account is not complete");
        }
        loggedInPatientID = patient.getPatientID();
        ServerLog.info(clientName + ": LOGIN OK (patient " + loggedInPatientID + ")");
        return serverProtocol.okResponseWithObject(ServerProtocol.LOGIN, patient);
    }

    /** Stores a questionnaire (the server adds the date) and returns its ID */
    private String handleSubmitSignsAndSymptoms(JsonObject data) throws ServerProtocolException {
        requireLoggedIn();
        SignsAndSymptoms questionnaire = serverProtocol.parseSignsAndSymptoms(data);
        requireOwnData(questionnaire.getPatientID());
        requireChosenDoctor(questionnaire.getPatientID());
        int signsAndSymptomsID = monitoringService.submitSignsAndSymptoms(questionnaire);
        ServerLog.info(clientName + ": SUBMIT_SIGNS_AND_SYMPTOMS OK (questionnaire " + signsAndSymptomsID + ")");
        return serverProtocol.okResponseWithID(ServerProtocol.SUBMIT_SIGNS_AND_SYMPTOMS, "signsAndSymptomsID", signsAndSymptomsID);
    }

    /** Stores the monitoring session (PENDING_SUBMISSION) and returns its ID; the signal blocks come after */
    private String handleSubmitMonitoringSession(JsonObject data) throws ServerProtocolException {
        requireLoggedIn();
        MonitoringSession monitoringSession = serverProtocol.parseMonitoringSession(data);
        requireOwnData(monitoringSession.getPatientID());
        requireChosenDoctor(monitoringSession.getPatientID());

        // The questionnaire of the session must exist and belong to the same patient
        SignsAndSymptoms questionnaire = doctorService.getSignsAndSymptomsById(monitoringSession.getSignsAndSymptomsID());
        if (questionnaire == null || questionnaire.getPatientID() != loggedInPatientID) {
            throw new IllegalArgumentException("The questionnaire of this monitoring session was not found");
        }
        // One questionnaire = one monitoring session (signs_and_symptoms_id is UNIQUE in the table)
        boolean alreadyUsed = doctorService.getPatientsMonitoringSessions(loggedInPatientID).stream()
                .anyMatch(existing -> monitoringSession.getSignsAndSymptomsID().equals(existing.getSignsAndSymptomsID()));
        if (alreadyUsed) {
            throw new IllegalArgumentException("This questionnaire already has a monitoring session. Please fill in a new questionnaire");
        }

        int monitoringSessionID = monitoringService.submitMonitoringSession(monitoringSession);
        ServerLog.info(clientName + ": SUBMIT_MONITORING_SESSION OK (session " + monitoringSessionID + ", "
                + monitoringSession.getSignalMeasured() + ")");
        return serverProtocol.okResponseWithID(ServerProtocol.SUBMIT_MONITORING_SESSION, "monitoringSessionID", monitoringSessionID);
    }

    /** Stores one of the 60 blocks of a recording. Every block gets its own OK or ERROR response */
    private String handleSubmitMonitoring(JsonObject data) throws ServerProtocolException, StorageException {
        int patientID = requireLoggedIn();
        MonitoringBlock block = serverProtocol.parseMonitoringBlock(data);

        Path finishedFile = monitoringService.storeBlock(patientID, block);

        if (block.getBlockIndex() == 0) {
            // remembered only after storeBlock accepted it, so it is surely a session of this patient
            recordingsStartedHere.add(block.getMonitoringSessionID());
            ServerLog.info(clientName + ": SUBMIT_MONITORING started (session " + block.getMonitoringSessionID() + ")");
        }
        if (finishedFile != null) {
            recordingsStartedHere.remove(block.getMonitoringSessionID());
            ServerLog.info(clientName + ": SUBMIT_MONITORING finished, " + ServerProtocol.TOTAL_BLOCKS
                    + " blocks saved in " + finishedFile.getFileName());
        }
        return serverProtocol.okResponse(ServerProtocol.SUBMIT_MONITORING);
    }

    /** returns the monitoring sessions of the logged-in patient */
    private String handleGetMonitoringSessions(JsonObject data) throws ServerProtocolException {
        requireLoggedIn();
        int patientID = serverProtocol.parsePatientID(data);
        requireOwnData(patientID);
        List<MonitoringSession> monitoringSessions = doctorService.getPatientsMonitoringSessions(patientID);
        return serverProtocol.okResponseWithObject(ServerProtocol.GET_MONITORING_SESSIONS, monitoringSessions);
    }

    /** Returns the doctors that the administrator has approved */
    private String handleGetDoctors() {
        requireLoggedIn();
        List<Doctor> doctors = patientService.getAvailableDoctors();
        return serverProtocol.okResponseWithObject(ServerProtocol.GET_DOCTORS, doctors);
    }

    /** assigns an approved doctor to the logged-in patient */
    private String handleChooseDoctor(JsonObject data) throws ServerProtocolException {
        requireLoggedIn();
        ChooseDoctorRequest request = serverProtocol.parseChooseDoctor(data);
        requireOwnData(request.patientID());

        Doctor doctor = doctorService.getDoctorById(request.doctorID());
        if (doctor == null || doctor.getStatus() != AccountStatus.APPROVED) {
            throw new IllegalArgumentException("This doctor is not available");
        }
        patientService.assignDoctorToPatient(request.patientID(), request.doctorID());
        ServerLog.info(clientName + ": CHOOSE_DOCTOR OK (doctor " + request.doctorID() + ")");
        return serverProtocol.okResponse(ServerProtocol.CHOOSE_DOCTOR);
    }

    /** Changes the personal data of the logged-in patient. Gender and doctor are not sent, so they are kept */
    private String handleUpdatePatientInfo(JsonObject data) throws ServerProtocolException, InvalidInputException {
        requireLoggedIn();
        UpdatePatientInfoRequest request = serverProtocol.parseUpdatePatientInfo(data);
        requireOwnData(request.patientID());

        Patient current = patientService.getPatientById(request.patientID());
        if (current == null) {
            throw new IllegalStateException("The patient was not found");
        }
        // the Patient constructor checks the date of birth and the phone number again
        Patient updated = new Patient(request.patientID(), current.getAssignedDoctorID(), request.name(),
                request.surname(), request.email(), request.dateOfBirth(), request.phoneNumber(),
                current.getGender(), current.getMonitoringSessionList());
        patientService.updatePatientsData(updated);
        ServerLog.info(clientName + ": UPDATE_PATIENT_INFO OK");
        return serverProtocol.okResponse(ServerProtocol.UPDATE_PATIENT_INFO);
    }

    /** Returns all the questionnaires of the logged-in patient */
    private String handleGetSignsAndSymptomsQuestionnaires(JsonObject data) throws ServerProtocolException {
        requireLoggedIn();
        int patientID = serverProtocol.parsePatientID(data);
        requireOwnData(patientID);
        List<SignsAndSymptoms> questionnaires = doctorService.getPatientsSignsAndSymptomsQuestionnaires(patientID);
        return serverProtocol.okResponseWithObject(ServerProtocol.GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES, questionnaires);
    }

    // Doctor application: one private method per action

    /** Creates the doctor account and profile in one step (PENDING_APPROVAL) and returns its doctorID */
    private String handleDoctorRegistration(JsonObject data) throws ServerProtocolException, InvalidInputException {
        DoctorRegistrationRequest request = serverProtocol.parseDoctorRegistration(data);
        int doctorID = authenticationService.registerDoctor(request.user(), request.name(), request.surname(),
                request.email(), request.doctorSpecialty(), request.gender());
        ServerLog.info(clientName + ": DOCTOR_REGISTRATION OK (doctor " + doctorID + ", waiting for the administrator)");
        return serverProtocol.okResponseWithID(ServerProtocol.DOCTOR_REGISTRATION, "doctorID", doctorID);
    }

    /** Checks username and password of a doctor approved by the administrator and returns the Doctor */
    private String handleDoctorLogin(JsonObject data) throws ServerProtocolException {
        LoginRequest login = serverProtocol.parseLogin(data);
        loggedInPatientID = null; // a new login (even a failed one) closes the previous session of this connection
        loggedInDoctorID = null;
        Doctor doctor = authenticationService.loginDoctor(login.username(), login.password());
        loggedInDoctorID = doctor.getDoctorID();
        ServerLog.info(clientName + ": DOCTOR_LOGIN OK (doctor " + loggedInDoctorID + ")");
        return serverProtocol.okResponseWithObject(ServerProtocol.DOCTOR_LOGIN, doctor);
    }

    /** Returns the patients that chose the logged-in doctor, each one with its monitoring sessions */
    private String handleGetAssignedPatients() {
        int doctorID = requireDoctorLoggedIn();
        List<Patient> patients = doctorService.getAssignedPatients(doctorID);
        return serverProtocol.okResponseWithObject(ServerProtocol.GET_ASSIGNED_PATIENTS, patients);
    }

    /** Returns the questionnaires of one patient of the doctor (newest first), each one with its date */
    private String handleGetPatientSignsAndSymptoms(JsonObject data) throws ServerProtocolException {
        requireDoctorLoggedIn();
        int patientID = serverProtocol.parsePatientID(data);
        requireOwnPatient(patientID);
        List<SignsAndSymptoms> questionnaires = new ArrayList<>(doctorService.getPatientsSignsAndSymptomsQuestionnaires(patientID));
        questionnaires.sort(Comparator.comparing(SignsAndSymptoms::getSignsAndSymptomsID).reversed());
        return serverProtocol.okResponseWithObject(ServerProtocol.GET_PATIENT_SIGNS_AND_SYMPTOMS, questionnaires);
    }

    /** Returns the monitoring sessions of one patient of the doctor (newest first), with the comments of the doctor */
    private String handleGetPatientMonitoringSessions(JsonObject data) throws ServerProtocolException {
        requireDoctorLoggedIn();
        int patientID = serverProtocol.parsePatientID(data);
        requireOwnPatient(patientID);
        List<MonitoringSession> monitoringSessions = doctorService.getPatientsMonitoringSessions(patientID);
        return serverProtocol.okResponseWithObject(ServerProtocol.GET_PATIENT_MONITORING_SESSIONS, monitoringSessions);
    }

    /** Reads one signal (ECG or EMG) of a session from its CSV file and sends all its values */
    private String handleGetMonitoringSignal(JsonObject data) throws ServerProtocolException, StorageException {
        requireDoctorLoggedIn();
        SignalRequest request = serverProtocol.parseSignalRequest(data);
        requireSessionOfOwnPatient(request.monitoringSessionID());
        int[] values = monitoringService.readSignal(request.monitoringSessionID(), request.signal());
        ServerLog.info(clientName + ": GET_MONITORING_SIGNAL OK (session " + request.monitoringSessionID() + ", "
                + request.signal() + ", " + values.length + " samples)");
        return serverProtocol.okSignalResponse(request.monitoringSessionID(), request.signal(), values);
    }

    /** Saves (or replaces) the comment of the doctor about one session */
    private String handleSubmitFeedback(JsonObject data) throws ServerProtocolException {
        requireDoctorLoggedIn();
        FeedbackRequest request = serverProtocol.parseFeedback(data);
        requireSessionOfOwnPatient(request.monitoringSessionID());
        doctorService.saveDoctorFeedback(request.monitoringSessionID(), request.feedback());
        ServerLog.info(clientName + ": SUBMIT_FEEDBACK OK (session " + request.monitoringSessionID() + ")");
        return serverProtocol.okResponse(ServerProtocol.SUBMIT_FEEDBACK);
    }

    // Helpers

    /** @return the logged-in patient ID; throws if nobody has logged in on this connection */
    private int requireLoggedIn() {
        Integer patientID = loggedInPatientID;
        if (patientID == null) {
            throw new IllegalStateException("Please log in first");
        }
        return patientID;
    }

    /** A patient can only send or read his/her own data */
    private void requireOwnData(int patientIDInRequest) {
        if (patientIDInRequest != requireLoggedIn()) {
            throw new IllegalArgumentException("You can only send or read your own data");
        }
    }

    /**
     * A patient can only send questionnaires and recordings after choosing a doctor in "Find a doctor": every piece of
     * data that reaches the hospital must have a doctor who can review it (the doctor application only shows the
     * patients that chose that doctor).
     */
    private void requireChosenDoctor(int patientID) {
        Patient patient = patientService.getPatientById(patientID);
        if (patient == null || patient.getAssignedDoctorID() <= 0) {
            throw new IllegalStateException("Please choose your doctor first (Find a doctor) before sending signs, symptoms or recordings");
        }
    }

    /**
     * Deletes the account of an unfinished registration of this connection (USER_REGISTRATION done, but
     * CLIENT_REGISTRATION never arrived). It never throws, because it is also called when the connection closes.
     */
    private void cancelUnfinishedRegistration() {
        Integer userID = registeredUserID;
        registeredUserID = null;
        if (userID == null) {
            return;
        }
        try {
            if (authenticationService.cancelUnfinishedRegistration(userID)) {
                ServerLog.info(clientName + ": unfinished registration of user " + userID + " cancelled (step 2 never arrived)");
            }
        } catch (RuntimeException e) {
            ServerLog.error(clientName + ": the unfinished registration of user " + userID + " could not be cancelled: " + e.getMessage());
        }
    }

    /** @return the logged-in doctor ID; throws if no doctor has logged in on this connection */
    private int requireDoctorLoggedIn() {
        Integer doctorID = loggedInDoctorID;
        if (doctorID == null) {
            throw new IllegalStateException("Please log in as a doctor first");
        }
        return doctorID;
    }

    /**
     * A doctor can only see the patients that chose him/her. A patient that does not exist gets the same message,
     * so a doctor cannot find out which patient IDs exist.
     */
    private void requireOwnPatient(int patientID) {
        int doctorID = requireDoctorLoggedIn();
        Patient patient = patientService.getPatientById(patientID);
        if (patient == null || patient.getAssignedDoctorID() != doctorID) {
            throw new IllegalArgumentException("This patient is not one of your patients");
        }
    }

    /** The session must exist and belong to a patient of the logged-in doctor (one message for both cases) */
    private void requireSessionOfOwnPatient(int monitoringSessionID) {
        int doctorID = requireDoctorLoggedIn();
        MonitoringSession monitoringSession = doctorService.getMonitoringSessionById(monitoringSessionID);
        Patient patient = (monitoringSession == null) ? null : patientService.getPatientById(monitoringSession.getPatientID());
        if (patient == null || patient.getAssignedDoctorID() != doctorID) {
            throw new IllegalArgumentException("This monitoring session is not of one of your patients");
        }
    }

    /**
     * Builds an ERROR response with the same action as the request. SUBMIT_MONITORING errors also carry the
     * index of the block that failed, as PatientProtocol requires.
     */
    private String error(String jsonRequest, String action, String info) {
        if (ServerProtocol.UNKNOWN_ACTION.equals(action)) {
            action = serverProtocol.readActionOrUnknown(jsonRequest); // the request could not be parsed completely
        }
        ServerLog.error(clientName + ": " + action + " ERROR: " + info);
        if (ServerProtocol.SUBMIT_MONITORING.equals(action)) {
            return serverProtocol.monitoringBlockErrorResponse(serverProtocol.readBlockIndexOrZero(jsonRequest), info);
        }
        return serverProtocol.errorResponse(action, info);
    }
}