package server.controller;

import server.exceptions.InvalidInputException;
import server.exceptions.StorageException;
import server.infrastructure.logging.ServerLog;
import server.infrastructure.protocol.ServerProtocol;
import server.infrastructure.protocol.ServerProtocolException;
import server.model.Doctor;
import server.model.MonitoringBlock;
import server.model.MonitoringSession;
import server.model.Patient;
import server.model.SignsAndSymptoms;
import server.model.User;
import server.model.enums.AccountStatus;
import server.model.enums.SignalMeasured;
import server.service.AuthenticationService;
import server.service.DoctorService;
import server.service.MonitoringService;
import server.service.PatientService;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Coordinates the requests received from one connected client (patient or doctor application).
 */
public class ServerController {
    private final ServerProtocol serverProtocol; // JSON text-based protocol (shared by all the clients)
    private final AuthenticationService authenticationService; // registration and login
    private final PatientService patientService; // patient profile and choice of doctor
    private final DoctorService doctorService; // doctor profile and assigned patients
    private final MonitoringService monitoringService; // questionnaires, monitoring sessions, recordings and feedback

    /*
     * NOTE:
     * HospitalServer creates ONE ServerController for each connected client. That is why this class can remember the
     * state of its own connection (who is logged in), and two clients never share these attributes.
     * The protocol and the services, on the other hand, are shared by all the clients.
     * */

    // State of THIS connection only
    private Integer registeredUserID = null; // account created with USER_REGISTRATION, waiting for CLIENT_REGISTRATION
    private volatile Integer loggedInPatientID = null; // patient that did LOGIN on this connection
    private volatile Integer loggedInDoctorID = null; // doctor that did DOCTOR_LOGIN on this connection
    // NOTE: "volatile" because these two attributes are also read by another thread (the administrator window, to
    //show who is connected). volatile guarantees that the other thread always sees the latest value
    private final List<Integer> recordingsStartedHere = new ArrayList<>(); // sessions whose signal blocks are being received
    private int currentBlockIndex = 0; // index of the last SUBMIT_MONITORING block that was read (needed for its ERROR response)
    private String clientName = "Client"; // name used in the server log, for example "Client 3"

    /**
     * Constructor that receives the protocol and the services shared by all the clients.
     * @param serverProtocol converts JSON to objects and objects to JSON
     * @param authenticationService registration and login of patients and doctors
     * @param patientService patient profile and choice of doctor
     * @param doctorService doctor profile and assigned patients
     * @param monitoringService questionnaires, monitoring sessions, recordings and doctor feedback
     */
    public ServerController(ServerProtocol serverProtocol, AuthenticationService authenticationService, PatientService patientService,
                            DoctorService doctorService, MonitoringService monitoringService) {
        this.serverProtocol = Objects.requireNonNull(serverProtocol, "The server protocol cannot be null");
        this.authenticationService = Objects.requireNonNull(authenticationService, "The authentication service cannot be null");
        this.patientService = Objects.requireNonNull(patientService, "The patient service cannot be null");
        this.doctorService = Objects.requireNonNull(doctorService, "The doctor service cannot be null");
        this.monitoringService = Objects.requireNonNull(monitoringService, "The monitoring service cannot be null");
    }

    /**
     * Answers one request. This is the only method that ClientHandler calls for each received line.
     * IMPORTANT: this method never throws an exception. Every problem becomes an ERROR response with an explanation
     * in the "info" field, so a wrong request never stops the thread of the client nor the server.
     * @param jsonRequest JSON-format string (one line) received from the client
     * @return the JSON-format response (OK or ERROR) to be sent back to the client
     */
    public String handleRequest(String jsonRequest) {
        // First, we find out which action is requested. If the request cannot even be read (not JSON, unknown action...)
        //we answer with the action UNKNOWN
        String action;
        try {
            action = serverProtocol.getRequestAction(jsonRequest);
        } catch (ServerProtocolException e) {
            ServerLog.error(clientName + ": invalid request: " + e.getMessage());
            return serverProtocol.toJsonError(ServerProtocol.UNKNOWN_ACTION, e.getMessage());
        }

        try {
            // Call the method that handles the requested action
            switch (action) {
                // Patient application
                case ServerProtocol.USER_REGISTRATION:
                    return handleUserRegistration(jsonRequest);
                case ServerProtocol.CLIENT_REGISTRATION:
                    return handleClientRegistration(jsonRequest);
                case ServerProtocol.LOGIN:
                    return handleLogin(jsonRequest);
                case ServerProtocol.SUBMIT_SIGNS_AND_SYMPTOMS:
                    return handleSubmitSignsAndSymptoms(jsonRequest);
                case ServerProtocol.SUBMIT_MONITORING_SESSION:
                    return handleSubmitMonitoringSession(jsonRequest);
                case ServerProtocol.SUBMIT_MONITORING:
                    return handleSubmitMonitoring(jsonRequest);
                case ServerProtocol.GET_MONITORING_SESSIONS:
                    return handleGetMonitoringSessions(jsonRequest);
                case ServerProtocol.GET_DOCTORS:
                    return handleGetDoctors(jsonRequest);
                case ServerProtocol.CHOOSE_DOCTOR:
                    return handleChooseDoctor(jsonRequest);
                case ServerProtocol.UPDATE_PATIENT_INFO:
                    return handleUpdatePatientInfo(jsonRequest);
                case ServerProtocol.GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES:
                    return handleGetSignsAndSymptomsQuestionnaires(jsonRequest);

                // Doctor application
                case ServerProtocol.DOCTOR_REGISTRATION:
                    return handleDoctorRegistration(jsonRequest);
                case ServerProtocol.DOCTOR_LOGIN:
                    return handleDoctorLogin(jsonRequest);
                case ServerProtocol.GET_ASSIGNED_PATIENTS:
                    return handleGetAssignedPatients(jsonRequest);
                case ServerProtocol.GET_PATIENT_SIGNS_AND_SYMPTOMS:
                    return handleGetPatientSignsAndSymptoms(jsonRequest);
                case ServerProtocol.GET_PATIENT_MONITORING_SESSIONS:
                    return handleGetPatientMonitoringSessions(jsonRequest);
                case ServerProtocol.GET_MONITORING_SIGNAL:
                    return handleGetMonitoringSignal(jsonRequest);
                case ServerProtocol.SUBMIT_FEEDBACK:
                    return handleSubmitFeedback(jsonRequest);

                default: // NOTE: this can never happen, since getRequestAction() already rejects unknown actions
                    return buildErrorResponse(action, "Unknown action");
            }

        } catch (ServerProtocolException | InvalidInputException e) {
            // The request, or one of its values, is not valid: the client can correct it and try again
            return buildErrorResponse(action, e.getMessage());

        } catch (IllegalArgumentException | IllegalStateException | SecurityException e) {
            // A rule was not fulfilled (e.g., wrong password, username already used, not logged in, data of another patient...)
            // NOTE: the services also wrap the database errors inside an IllegalStateException, so we write the original
            //cause in the server log
            if (e.getCause() != null) {
                ServerLog.error(clientName + ": " + action + " failed because of: " + e.getCause().getMessage());
            }
            return buildErrorResponse(action, e.getMessage());

        } catch (StorageException e) {
            // The database or a recording file could not be read or written
            ServerLog.error(clientName + ": storage error in " + action + ": " + e.getMessage());
            return buildErrorResponse(action, "The server could not save or read the data. Please try again later");

        } catch (RuntimeException e) {
            // Any other unexpected error (a bug) must not kill the thread of this client
            ServerLog.error(clientName + ": unexpected error in " + action + ": " + e);
            e.printStackTrace();
            return buildErrorResponse(action, "Unexpected server error");
        }
    }

    /**
     * Called by ClientHandler when the connection is closed (normally or abruptly).
     * The unfinished recordings of this connection are cancelled, so that no incomplete file is left and the session
     * can be submitted again later.
     */
    public void connectionClosed() {
        Integer patientID = loggedInPatientID;
        if (patientID != null) {
            for (int monitoringSessionID : recordingsStartedHere) {
                try {
                    if (monitoringService.cancelIncompleteMonitoringSessionSubmission(patientID, monitoringSessionID)) {
                        ServerLog.info(clientName + ": unfinished recording of session " + monitoringSessionID
                                + " cancelled (the client disconnected)");
                    }
                } catch (StorageException | RuntimeException e) {
                    ServerLog.error(clientName + ": the recording of session " + monitoringSessionID
                            + " could not be cancelled: " + e.getMessage());
                }
            }
        }
        recordingsStartedHere.clear();
        cancelUnfinishedRegistration(); // step 1 of the registration done but step 2 never arrived: the username must not stay blocked
        loggedInPatientID = null;
        loggedInDoctorID = null;
    }


    /// PATIENT APPLICATION: ONE METHOD PER ACTION

    /**
     * USER_REGISTRATION (registration 1/2): creates the account (username + hashed password).
     */
    private String handleUserRegistration(String jsonRequest) throws ServerProtocolException {
        User user = serverProtocol.fromJsonUserRegistration(jsonRequest);

        // If the patient went back from step 2 and did step 1 again, the previous unfinished account is deleted
        cancelUnfinishedRegistration();

        int userID = authenticationService.registerUser(user); // throws IllegalArgumentException if the username is used
        registeredUserID = userID; // only this connection can now complete the registration of this account

        ServerLog.info(clientName + ": USER_REGISTRATION OK (new user " + userID + ")");
        return serverProtocol.toJsonUserRegistration(userID);
    }

    /**
     * CLIENT_REGISTRATION (registration 2/2): stores the personal information of the account created in step 1.
     */
    private String handleClientRegistration(String jsonRequest) throws ServerProtocolException, InvalidInputException {
        Patient patient = serverProtocol.fromJsonClientRegistration(jsonRequest);

        // The patient ID must be the user ID created in step 1 on THIS connection
        if (registeredUserID == null || patient.getPatientID() != registeredUserID) {
            throw new IllegalStateException("Please create the account first (step 1 of the registration)");
        }

        authenticationService.registerPatient(patient);
        registeredUserID = null; // the registration is finished

        ServerLog.info(clientName + ": CLIENT_REGISTRATION OK (patient " + patient.getPatientID() + ")");
        return serverProtocol.toJsonClientRegistration(true);
    }

    /**
     * LOGIN: checks the username and password and returns the Patient with all their information.
     */
    private String handleLogin(String jsonRequest) throws ServerProtocolException {
        User credentials = serverProtocol.fromJsonLogin(jsonRequest);

        // A new login (even a failed one) closes the previous session of this connection
        loggedInPatientID = null;
        loggedInDoctorID = null;

        Patient patient = authenticationService.loginPatient(credentials.getUsername(), credentials.getPassword()); // throws
        //IllegalArgumentException if the username or password are wrong
        if (patient == null) {
            throw new IllegalStateException("The registration of this account is not complete");
        }
        loggedInPatientID = patient.getPatientID();

        ServerLog.info(clientName + ": LOGIN OK (patient " + loggedInPatientID + ")");
        return serverProtocol.toJsonLogin(patient);
    }

    /**
     * SUBMIT_SIGNS_AND_SYMPTOMS: stores the questionnaire and returns its ID (the patient needs it for the monitoring session).
     */
    private String handleSubmitSignsAndSymptoms(String jsonRequest) throws ServerProtocolException, StorageException {
        int patientID = requirePatientLoggedIn();
        SignsAndSymptoms questionnaire = serverProtocol.fromJsonSignsAndSymptoms(jsonRequest);
        requireChosenDoctor(patientID);

        // NOTE: the service checks that the questionnaire belongs to the logged-in patient
        int signsAndSymptomsID = monitoringService.submitSignsAndSymptoms(patientID, questionnaire);

        ServerLog.info(clientName + ": SUBMIT_SIGNS_AND_SYMPTOMS OK (questionnaire " + signsAndSymptomsID + ")");
        return serverProtocol.toJsonSignsAndSymptoms(signsAndSymptomsID);
    }

    /**
     * SUBMIT_MONITORING_SESSION: stores the monitoring session (PENDING_SUBMISSION) and returns its ID.
     * The signal blocks (SUBMIT_MONITORING) are sent afterwards using this ID.
     */
    private String handleSubmitMonitoringSession(String jsonRequest) throws ServerProtocolException, StorageException {
        int patientID = requirePatientLoggedIn();
        MonitoringSession monitoringSession = serverProtocol.fromJsonMonitoringSession(jsonRequest);
        requireChosenDoctor(patientID);

        // NOTE: the service checks that the session and its questionnaire belong to the logged-in patient
        int monitoringSessionID = monitoringService.submitMonitoringSession(patientID, monitoringSession);

        ServerLog.info(clientName + ": SUBMIT_MONITORING_SESSION OK (session " + monitoringSessionID + ", "
                + monitoringSession.getSignalMeasured() + ")");
        return serverProtocol.toJsonMonitoringSession(monitoringSessionID);
    }

    /**
     * SUBMIT_MONITORING: stores ONE of the 60 blocks of a recording.
     * NOTE: this is the only action that involves several requests: every block gets its own OK or ERROR response.
     */
    private String handleSubmitMonitoring(String jsonRequest) throws ServerProtocolException, StorageException {
        currentBlockIndex = 0; // if the block cannot even be read, the ERROR response says that block 0 failed
        int patientID = requirePatientLoggedIn();
        MonitoringBlock block = serverProtocol.fromJsonMonitoring(jsonRequest);
        currentBlockIndex = block.getBlockIndex(); // from now on, an ERROR response contains the index of this block

        // Store the block. The service checks the owner of the session, the channels and the order of the blocks,
        //and it completes the recording when the last block (59) arrives
        monitoringService.submitMonitoring(patientID, block);

        int monitoringSessionID = block.getMonitoringSessionID();
        if (block.getBlockIndex() == 0) {
            // We remember the session, so that it can be cancelled if this client disconnects in the middle
            if (!recordingsStartedHere.contains(monitoringSessionID)) {
                recordingsStartedHere.add(monitoringSessionID);
            }
            ServerLog.info(clientName + ": SUBMIT_MONITORING started (session " + monitoringSessionID + ")");
        }
        if (block.getBlockIndex() == ServerProtocol.TOTAL_BLOCKS - 1) {
            recordingsStartedHere.remove(Integer.valueOf(monitoringSessionID)); // Integer.valueOf() so that remove()
            //deletes this value and not the element at this position of the list
            ServerLog.info(clientName + ": SUBMIT_MONITORING finished (session " + monitoringSessionID + ", "
                    + ServerProtocol.TOTAL_BLOCKS + " blocks saved)");
        }
        return serverProtocol.toJsonMonitoring(ServerProtocol.SUCCESSFUL_SUBMISSION);
    }

    /**
     * GET_MONITORING_SESSIONS: returns the completed monitoring sessions of the logged-in patient.
     */
    private String handleGetMonitoringSessions(String jsonRequest) throws ServerProtocolException, StorageException {
        int loggedInID = requirePatientLoggedIn();
        int patientID = serverProtocol.fromJsonGetMonitoringSessions(jsonRequest);
        requireOwnData(loggedInID, patientID);

        List<MonitoringSession> monitoringSessions = monitoringService.getPatientMonitoringSessions(patientID);
        return serverProtocol.toJsonGetMonitoringSessions(monitoringSessions);
    }

    /**
     * GET_DOCTORS: returns only the doctors whose account status is APPROVED.
     */
    private String handleGetDoctors(String jsonRequest) throws ServerProtocolException {
        requirePatientLoggedIn();
        serverProtocol.fromJsonGetDoctors(jsonRequest); // only validates the request (its "data" must be empty)

        List<Doctor> doctors = patientService.getAvailableDoctors();
        return serverProtocol.toJsonGetDoctors(doctors);
    }

    /**
     * CHOOSE_DOCTOR: assigns an approved doctor to the logged-in patient.
     */
    private String handleChooseDoctor(String jsonRequest) throws ServerProtocolException {
        int loggedInID = requirePatientLoggedIn();
        int[] ids = serverProtocol.fromJsonChooseDoctor(jsonRequest); // ids[0] = patientID, ids[1] = doctorID
        int patientID = ids[0];
        int doctorID = ids[1];
        requireOwnData(loggedInID, patientID);

        // Only approved doctors can be chosen
        Doctor doctor = doctorService.getDoctorById(doctorID);
        if (doctor == null || doctor.getStatus() != AccountStatus.APPROVED) {
            throw new IllegalArgumentException("This doctor is not available");
        }

        patientService.assignDoctorToPatient(patientID, doctorID);

        ServerLog.info(clientName + ": CHOOSE_DOCTOR OK (doctor " + doctorID + ")");
        return serverProtocol.toJsonChooseDoctor(true);
    }

    /**
     * UPDATE_PATIENT_INFO: changes the personal information of the logged-in patient.
     */
    private String handleUpdatePatientInfo(String jsonRequest) throws ServerProtocolException, InvalidInputException {
        int patientID = requirePatientLoggedIn();

        // We need the current patient to keep the attributes that are not sent (gender, assigned doctor and sessions)
        Patient currentPatient = patientService.getPatientById(patientID);
        if (currentPatient == null) {
            throw new IllegalStateException("The patient was not found");
        }
        // NOTE: the protocol rejects the request if its patientID is not the one of the logged-in patient
        Patient updatedPatient = serverProtocol.fromJsonUpdatePatientInfo(jsonRequest, currentPatient);

        patientService.updatePatientsData(updatedPatient);

        ServerLog.info(clientName + ": UPDATE_PATIENT_INFO OK");
        return serverProtocol.toJsonUpdatePatientInfo(true);
    }

    /**
     * GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES: returns the questionnaires of the completed sessions of the logged-in
     * patient (used for the PDF medical reports).
     */
    private String handleGetSignsAndSymptomsQuestionnaires(String jsonRequest) throws ServerProtocolException, StorageException {
        int loggedInID = requirePatientLoggedIn();
        int patientID = serverProtocol.fromJsonGetSignsAndSymptomsQuestionnaires(jsonRequest);
        requireOwnData(loggedInID, patientID);

        List<SignsAndSymptoms> questionnaires = monitoringService.getPatientSignsAndSymptomsQuestionnaires(patientID);
        return serverProtocol.toJsonGetSignsAndSymptomsQuestionnaires(questionnaires);
    }


    /// DOCTOR APPLICATION: ONE METHOD PER ACTION

    /**
     * DOCTOR_REGISTRATION: creates the doctor account and profile in one step (status PENDING_APPROVAL, until the
     * administrator approves it).
     */
    private String handleDoctorRegistration(String jsonRequest) throws ServerProtocolException {
        User user = serverProtocol.fromJsonDoctorRegistrationAccount(jsonRequest);
        Doctor doctor = serverProtocol.fromJsonDoctorRegistrationProfile(jsonRequest);

        int doctorID = authenticationService.registerDoctor(user, doctor.getName(), doctor.getSurname(),
                doctor.getEmail(), doctor.getDoctorSpecialty(), doctor.getGender());

        ServerLog.info(clientName + ": DOCTOR_REGISTRATION OK (doctor " + doctorID + ", waiting for the administrator)");
        return serverProtocol.toJsonDoctorRegistration(doctorID);
    }

    /**
     * DOCTOR_LOGIN: checks the username and password of a doctor approved by the administrator.
     */
    private String handleDoctorLogin(String jsonRequest) throws ServerProtocolException {
        User credentials = serverProtocol.fromJsonDoctorLogin(jsonRequest);

        // A new login (even a failed one) closes the previous session of this connection
        loggedInPatientID = null;
        loggedInDoctorID = null;

        Doctor doctor = authenticationService.loginDoctor(credentials.getUsername(), credentials.getPassword());
        loggedInDoctorID = doctor.getDoctorID();

        ServerLog.info(clientName + ": DOCTOR_LOGIN OK (doctor " + loggedInDoctorID + ")");
        return serverProtocol.toJsonDoctorLogin(doctor);
    }

    /**
     * GET_ASSIGNED_PATIENTS: returns the patients that chose the logged-in doctor.
     */
    private String handleGetAssignedPatients(String jsonRequest) throws ServerProtocolException {
        int doctorID = requireDoctorLoggedIn();
        serverProtocol.fromJsonGetAssignedPatients(jsonRequest); // only validates the request (its "data" must be empty)

        List<Patient> patients = doctorService.getAssignedPatients(doctorID);
        return serverProtocol.toJsonGetAssignedPatients(patients);
    }

    /**
     * GET_PATIENT_SIGNS_AND_SYMPTOMS: returns the questionnaires of the completed sessions of one patient of the doctor.
     */
    private String handleGetPatientSignsAndSymptoms(String jsonRequest) throws ServerProtocolException, StorageException {
        int doctorID = requireDoctorLoggedIn();
        int patientID = serverProtocol.fromJsonGetPatientSignsAndSymptoms(jsonRequest);
        requireOwnPatient(doctorID, patientID);

        List<SignsAndSymptoms> questionnaires = monitoringService.getPatientSignsAndSymptomsQuestionnaires(patientID);
        return serverProtocol.toJsonGetPatientSignsAndSymptoms(questionnaires);
    }

    /**
     * GET_PATIENT_MONITORING_SESSIONS: returns the completed monitoring sessions of one patient of the doctor.
     */
    private String handleGetPatientMonitoringSessions(String jsonRequest) throws ServerProtocolException, StorageException {
        int doctorID = requireDoctorLoggedIn();
        int patientID = serverProtocol.fromJsonGetPatientMonitoringSessions(jsonRequest);
        requireOwnPatient(doctorID, patientID);

        List<MonitoringSession> monitoringSessions = monitoringService.getPatientMonitoringSessions(patientID);
        return serverProtocol.toJsonGetPatientMonitoringSessions(monitoringSessions);
    }

    /**
     * GET_MONITORING_SIGNAL: reads one signal (ECG or EMG) of a completed session and sends all its values.
     */
    private String handleGetMonitoringSignal(String jsonRequest) throws ServerProtocolException, StorageException {
        int doctorID = requireDoctorLoggedIn();
        int monitoringSessionID = serverProtocol.fromJsonGetMonitoringSignalSessionID(jsonRequest);
        SignalMeasured signal = serverProtocol.fromJsonGetMonitoringSignalType(jsonRequest);

        // NOTE: the service checks that the session belongs to a patient of this doctor
        int[] values = monitoringService.getMonitoringSignal(doctorID, monitoringSessionID, signal);

        ServerLog.info(clientName + ": GET_MONITORING_SIGNAL OK (session " + monitoringSessionID + ", "
                + signal + ", " + values.length + " samples)");
        return serverProtocol.toJsonGetMonitoringSignal(monitoringSessionID, signal, values);
    }

    /**
     * SUBMIT_FEEDBACK: saves (or replaces) the comment of the doctor about one completed monitoring session.
     * NOTE: the comment is stored apart from the measurements, so the original measurements are never modified.
     */
    private String handleSubmitFeedback(String jsonRequest) throws ServerProtocolException, StorageException {
        int doctorID = requireDoctorLoggedIn();
        int monitoringSessionID = serverProtocol.fromJsonSubmitFeedbackSessionID(jsonRequest);
        String feedback = serverProtocol.fromJsonSubmitFeedbackText(jsonRequest);

        // NOTE: the service checks that the session belongs to a patient of this doctor
        monitoringService.saveDoctorFeedback(doctorID, monitoringSessionID, feedback);

        ServerLog.info(clientName + ": SUBMIT_FEEDBACK OK (session " + monitoringSessionID + ")");
        return serverProtocol.toJsonSubmitFeedback(true);
    }


    /// GETTERS AND SETTERS (used by ClientHandler and by the administrator window)

    public Integer getLoggedInPatientID() {
        return loggedInPatientID;
    }

    public Integer getLoggedInDoctorID() {
        return loggedInDoctorID;
    }

    public void setClientName(String clientName) {
        this.clientName = clientName;
    }


    // Private helper methods

    /**
     * Builds the ERROR response with the same action as the request.
     * Special case: SUBMIT_MONITORING errors must also contain the index of the failed block (PatientProtocol requires it).
     * @param action action of the request
     * @param info reason of the error, shown to the user
     * @return the JSON-format ERROR response
     */
    private String buildErrorResponse(String action, String info) {
        if (info == null || info.isBlank()) {
            info = "Unknown server error"; // toJsonError() does not accept an empty explanation
        }
        ServerLog.error(clientName + ": " + action + " ERROR: " + info);

        if (ServerProtocol.SUBMIT_MONITORING.equals(action)) {
            return serverProtocol.toJsonMonitoringError(currentBlockIndex, info);
        }
        return serverProtocol.toJsonError(action, info);
    }

    /**
     * Checks that a patient has logged in on this connection.
     * @return the ID of the logged-in patient
     * @throws IllegalStateException if no patient has logged in
     */
    private int requirePatientLoggedIn() {
        Integer patientID = loggedInPatientID;
        if (patientID == null) {
            throw new IllegalStateException("Please log in first");
        }
        return patientID;
    }

    /**
     * Checks that the patient ID of the request is the logged-in patient: a patient can only read their own data.
     * @param loggedInID ID of the logged-in patient
     * @param patientIDInRequest patient ID received in the request
     * @throws IllegalArgumentException if the patient ID belongs to another patient
     */
    private void requireOwnData(int loggedInID, int patientIDInRequest) {
        if (patientIDInRequest != loggedInID) {
            throw new IllegalArgumentException("You can only send or read your own data");
        }
    }

    /**
     * Checks that the patient has chosen a doctor (Find a doctor panel). Every questionnaire and recording that reaches
     * the hospital must have a doctor who can review it.
     * @param patientID ID of the patient
     * @throws IllegalStateException if the patient has no assigned doctor
     */
    private void requireChosenDoctor(int patientID) {
        Patient patient = patientService.getPatientById(patientID);
        if (patient == null || patient.getAssignedDoctorID() <= 0) {
            throw new IllegalStateException("Please choose your doctor first (Find a doctor) before sending signs, symptoms or recordings");
        }
    }

    /**
     * Checks that a doctor has logged in on this connection.
     * @return the ID of the logged-in doctor
     * @throws IllegalStateException if no doctor has logged in
     */
    private int requireDoctorLoggedIn() {
        Integer doctorID = loggedInDoctorID;
        if (doctorID == null) {
            throw new IllegalStateException("Please log in as a doctor first");
        }
        return doctorID;
    }

    /**
     * Checks that the patient chose the logged-in doctor: a doctor can only see their own patients.
     * NOTE: a patient that does not exist gets the same message, so a doctor cannot find out which patient IDs exist.
     * @param doctorID ID of the logged-in doctor
     * @param patientID ID of the patient
     * @throws IllegalArgumentException if the patient is not a patient of the logged-in doctor
     */
    private void requireOwnPatient(int doctorID, int patientID) {
        Patient patient = patientService.getPatientById(patientID);
        if (patient == null || patient.getAssignedDoctorID() != doctorID) {
            throw new IllegalArgumentException("This patient is not one of your patients");
        }
    }

    /**
     * Deletes the account of an unfinished registration of this connection (USER_REGISTRATION done, but
     * CLIENT_REGISTRATION never arrived). It never throws an exception, because it is also called when the connection closes.
     */
    private void cancelUnfinishedRegistration() {
        Integer userID = registeredUserID;
        registeredUserID = null;
        if (userID == null) {
            return; // there is no unfinished registration
        }
        try {
            if (authenticationService.cancelUnfinishedRegistration(userID)) {
                ServerLog.info(clientName + ": unfinished registration of user " + userID + " cancelled (step 2 never arrived)");
            }
        } catch (RuntimeException e) {
            ServerLog.error(clientName + ": the unfinished registration of user " + userID + " could not be cancelled: " + e.getMessage());
        }
    }
}
