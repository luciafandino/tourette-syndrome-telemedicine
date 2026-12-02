package patient.ui.controller;

import patient.exceptions.InvalidInputException;
import patient.infrastructure.bitalino.BITalino;
import patient.infrastructure.bitalino.Frame;
import patient.infrastructure.protocol.PatientProtocolException;
import patient.model.*;
import patient.model.enums.Gender;
import patient.model.enums.MonitoringState;
import patient.model.enums.SignalMeasured;
import patient.infrastructure.network.PatientServerConnection;
import patient.infrastructure.protocol.PatientProtocol;
import patient.service.MonitoringService;
import patient.service.NetworkService;
import patient.service.NetworkTask;
import patient.service.PDFReportGenerator;
import patient.ui.PatientActions;
import patient.ui.view.AppFrame;
import patient.ui.view.*;

import javax.swing.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Implements all the actions that a patient can perform, coordinates services and controls navigation.
 */
public class PatientController implements PatientActions {
    private AppFrame appFrame;
    private PatientMainPanel patientMainPanel;

    // POJOs
    private Patient loggedInPatient;
    private User registeredUser;

    private final MonitoringService monitoringService; // final because we only need one instance thought the PatientController lifetime
    // We reuse the same MonitoringService for different monitoring sessions, while the service itself creates a new AcquisitionTask for each acquisition

    // Network
    private final PatientServerConnection patientServerConnection;
    private final NetworkService networkService; // final because the reference to the object does not change. However,
    //its internal attributes can change each time a new network operation has been started
    private final PatientProtocol patientProtocol;

    // Signal acquisition constants
    private static final String BITALINO_MAC_ADDRESS = "98:D3:41:FD:4E:E8";
    private static final int SAMPLING_FREQUENCY_HZ = 100; // in Hz
    private static final int TARGET_DURATION_SECONDS = 10 * 60;
    private static final int DESIRED_FRAMES = SAMPLING_FREQUENCY_HZ * TARGET_DURATION_SECONDS;
    private static final int EMG_CHANNEL = 0;
    private static final int ECG_CHANNEL = 1;

    // GUI panel
    private StartCancelMonitoringPanel startCancelMonitoringPanel;
    private MonitoringSubmissionPanel monitoringSubmissionPanel;

    // Current monitoring information
    private SignsAndSymptoms currentSignsAndSymptoms; // questionnaire associated with the current monitoring workflow.
    //It remains stored locally until the signal acquisition has been completed
    private MonitoringSession currentMonitoringSession; // monitoring session associated with the current monitoring workflow
    private List<Frame> currentRecordedFrames; // physiological signal frames retained until successful submission

    // Monitoring management
    private Timer acquisitionPollTimer;
    private long acquisitionStartTime; // stores the value returned by System.nanoTime() when the acquisition task starts,
    //allowing us to calculate the elapsed time
    private boolean isCancellationRequested; // indicates that the patient has requested cancellation and that we must wait for the
    //acquisition thread to finish before leaving the panel

    // Submission management
    private int totalConfirmedBlocksCounter; // number of blocks that the server confirmed (OK) in the last submission attempt.
    //NOTE: a new attempt always starts again from block 0, because the server deletes an unfinished recording
    private static final int FRAMES_PER_BLOCK = 1000; // same value as in PatientProtocol and in the server
    private static final int TOTAL_BLOCKS = DESIRED_FRAMES / FRAMES_PER_BLOCK; // 60 blocks of 1000 frames
    private boolean isSubmissionInProgress;
    private Timer submissionPollTimer; // checks the progress of the background thread that sends the 60 blocks


    /**
     * Constructor of PatientController that receives an object of PatientServerConnection and creates both
     * an object of NetworkService and an instance of PatientProtocol.
     * @param patientServerConnection object of PatientServerConnection.
     */
    public PatientController(PatientServerConnection patientServerConnection) {
        this.patientServerConnection = Objects.requireNonNull(patientServerConnection, "The server connection cannot be null");
        this.patientProtocol = new PatientProtocol();
        this.networkService = new NetworkService(patientServerConnection, patientProtocol);
        this.monitoringService = new MonitoringService(new BITalino());
    }


    /**
     * Method that checks if there is an existent connection between the server and the patient and returns
     * true or false otherwise. This method makes use of the "isConnected" method of PatientServerConnection.
     * This method is used in PatientController, within methods such as "Login", "Register", and "ForgotPassword"
     * which are the first interactions between a user and the app and therefore require a successful connection.
     * That is, this method is called in all the methods that actually send a request to the server over the socket.
     * @return true if there is connection or false otherwise.
     */
    private boolean ensureConnected(){
        if(patientServerConnection.isConnected()){
            return true;
        }
        // The connection was lost AFTER the login (server restarted, network failure...). The server only remembers the
        //login while the connection is open, so the patient must log in again. A finished recording is kept in memory
        if(loggedInPatient != null){
            sessionLost();
            return false;
        }
        try{
            patientServerConnection.connect();
            return true;
        } catch (IOException e) {
            JOptionPane.showMessageDialog(appFrame,
                    "Unable to connect to the hospital server. Please verify that the server is running.",
                    "Connection Error",
                    JOptionPane.ERROR_MESSAGE);
            e.printStackTrace();
            return false;
        }
    }

    /**
     * Method that handles an unexpected violation of the communication protocol by informing the patient and reporting
     * the exception information for debugging purposes.
     * @param exception detected protocol exception
     */
    private void handleProtocolException(PatientProtocolException exception){
        JOptionPane.showMessageDialog(appFrame,"An invalid response was received from the server",
                "Protocol Error", JOptionPane.ERROR_MESSAGE);
        System.err.println("Protocol error type: " + exception.getErrorType());
        exception.printStackTrace();
    }

    /**
     * Handles a transport error of a background network task (server stopped, network down, no answer in time).
     * The NetworkTask has already closed the connection, so the server has forgotten the login of this patient.
     * @param error exception stored by the NetworkTask
     */
    private void handleNetworkFailure(Exception error){
        System.err.println("Network error: " + error);
        if(loggedInPatient != null){
            sessionLost(); // the patient must log in again
            return;
        }
        // Nobody is logged in (login or registration screens): the patient can simply try again
        JOptionPane.showMessageDialog(appFrame,
                "Could not communicate with the hospital server: " + error.getMessage()
                        + "\nPlease check that the server is running and try again.",
                "Network Error", JOptionPane.ERROR_MESSAGE);
    }

    /**
     * The connection was lost after the login: we go back to the login screen. A finished recording that was not sent
     * yet is NOT deleted, so the patient can send it after logging in again (see continueAfterLogin).
     */
    private void sessionLost(){
        try {
            patientServerConnection.close(); // a half-open connection must not be reused
        } catch (IOException e) {
            e.printStackTrace();
        }
        loggedInPatient = null;
        patientMainPanel = null;
        isSubmissionInProgress = false; // if a recording was being sent, the sending has stopped (it is kept)
        String message = "The connection with the hospital server was lost.\nPlease log in again.";
        if(hasRecordingWaitingToBeSent()){
            message += "\n\nYour recording has been kept: you can send it after logging in.";
        }
        JOptionPane.showMessageDialog(appFrame, message, "Connection Lost", JOptionPane.WARNING_MESSAGE);
        showLoginPanel();
    }

    public void setAppFrame(AppFrame appFrame) {
        this.appFrame = appFrame;
    }

    // BUSINESS LOGIC METHODS

    /**
     * Method that logs in a user whose username and password are received as parameter.
     * Internally, the method communicates with the server and fetches the information of the user according to
     * their username (if exists).
     * If login is successful, the user is redirected to the MainPanelPatient.
     */
    @Override
    public void login(String username, String password) throws InvalidInputException {
        // First, we check if there is an existent connection between the patient and the server
        if(!ensureConnected()){
            return;
        }

        try {
            // We create the login JSON request
            String jsonRequest = patientProtocol.toJsonLogin(username, password);

            // Start the background network task on NetworkService --> prevents overlapping requests
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms
            Timer timer = new Timer(50, new java.awt.event.ActionListener() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    // If the task is finished, we exit the method
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling (counting) once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we show a message and exit the method
                    if (task.getError() != null) {
                        handleNetworkFailure(task.getError()); // connection lost: see handleNetworkFailure
                        return;
                    }

                    // We retrieve a response form the server
                    try {
                        String response = task.getRawResponseFromServer();
                        // We deserialize the response obtained from the server and store it in a Patient object
                        loggedInPatient = patientProtocol.fromJsonLogin(response);

                        // We display the patient's dashboard (or the recording waiting to be sent) after successful login
                        continueAfterLogin();
                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    } catch (IllegalArgumentException | IllegalStateException ex) {
                        JOptionPane.showMessageDialog(appFrame, "Login failed: " + ex.getMessage(),
                                "Login Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(
                    appFrame,
                    ex.getMessage(),
                    "Login Error",
                    JOptionPane.ERROR_MESSAGE
            );
        }
    }

    /**
     * Method that registers a new user account in the hospital server.
     * Once the server confirms the registration, the assigned user ID is stored locally and the patient is redirected to the
     * personal information registration panel.
     * @param user user account to be registered
     */
    @Override
    public void registerUser(User user) {
        // Guard clauses
        Objects.requireNonNull(user, "The user cannot be null");

        // Ensure there is an existent connection between the patient and the server
        if(!ensureConnected()){
            return;
        }

        /*
        Try-catch block that generates a message (jsonRequest), which is used to implement the appropriate method of
        NetworkService that returns an object of NetworkTask. This NetworkTask object is further used to check task
        completion.
        This block also instantiates Timer, in order to check every 50 milliseconds whether the task of, in this case,
        registering the user, is finished or not and acts based on this.
         */
        try {
            // Create the registration request
            String jsonRequest = patientProtocol.toJsonUserRegistration(user);

            // Start the background network operation on NetworkService --> prevents overlapping requests
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms
            Timer timer = new Timer(50, new java.awt.event.ActionListener() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    // Continue polling while the task is running
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling (counting) once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we show a message and exit the method
                    if (task.getError() != null) {
                        JOptionPane.showMessageDialog(
                                appFrame,
                                "Error communicating with server: " + task.getError().getMessage(),
                                "Network Error",
                                JOptionPane.ERROR_MESSAGE
                        );
                        return;
                    }


                    try {
                        // Retrieve and validate the server's response (the assigned user ID)
                        String response = task.getRawResponseFromServer();
                        int userID = patientProtocol.fromJsonUserRegistration(response);
                        // NOTE: local variables references from an inner class must be final or effectively final

                        // Assign the ID generated by the database
                        user.setUserID(userID);

                        // Store the successfully registered user
                        registeredUser = user;

                        // Inform the user of the successful operation
                        JOptionPane.showMessageDialog(
                                appFrame,
                                "User account created successfully. "
                                        + "Please complete your personal information.",
                                "Registration Step 1 Complete",
                                JOptionPane.INFORMATION_MESSAGE);

                        // Continue to the second registration step
                        showRegisterPersonalInfoPatientPanel();

                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    }
                    catch (IllegalArgumentException | IllegalStateException ex) {
                        JOptionPane.showMessageDialog(appFrame, "User's registration data failed: " + ex.getMessage(),
                                "User's Registration Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(
                    appFrame,
                    ex.getMessage(),
                    "User's Registration Error",
                    JOptionPane.ERROR_MESSAGE
            );
        }
        // If the registration was unsuccessful, the patient remains in the account registration panel so that
        // he/she can correct their credentials and try again
    }

    /**
     * Method that registers the personal information of a previously registered user.
     * The patient profile is associated with the user ID generated during the first registration step.
     * Once the server confirms the registration, the application navigates back to the login panel.
     * @param name patient's name
     * @param surname patient's surname
     * @param gender patient's gender
     * @param email patient's email address
     * @param phone patient's phone number
     * @param dob patient's date of birth in YYYY-MM-DD format
     * @throws InvalidInputException if the patient information is invalid
     */
    @Override
    public void registerPatient(String name, String surname, String gender, String email, String phone, String dob) throws InvalidInputException {
        // Ensure that the first registration step has been completed
        if (registeredUser == null || registeredUser.getUserID() == null || registeredUser.getUserID() <=0) {
            JOptionPane.showMessageDialog(appFrame,
                    "You must complete the first registration step.",
                    "Registration Error",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        // Ensure that the server connection is available
        if (!ensureConnected()) {
            return;
        }
        try {
            // Create the patient using the previously assigned user ID
            Patient patient = new Patient(registeredUser.getUserID(), name, surname, email, LocalDate.parse(dob), phone, Gender.valueOf(gender));

            // Generate the registration request
            String jsonRequest = patientProtocol.toJsonClientRegistration(patient);

            // Start the background network operation
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // Check the completion of the network task
            Timer timer = new Timer(50, new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {

                    if (!task.isFinished()) {
                        return;
                    }

                    ((Timer) e.getSource()).stop();

                    // Check for network errors
                    if (task.getError() != null) {
                        handleNetworkFailure(task.getError()); // connection lost: see handleNetworkFailure
                        return;
                    }

                    try {
                        // Retrieve and validate the server response
                        String response = task.getRawResponseFromServer();
                        boolean successfulRequest = patientProtocol.fromJsonClientRegistration(response);

                        if (successfulRequest) {
                            // Registration has been completed successfully
                            registeredUser = null;

                            JOptionPane.showMessageDialog(appFrame,
                                    "Registration completed successfully. You can now log in.",
                                    "Registration Complete",
                                    JOptionPane.INFORMATION_MESSAGE);

                            // Navigate to the login panel
                            showLoginPanel();
                        } else {
                            JOptionPane.showMessageDialog(appFrame, "Unable to register your personal information. Please try again.",
                                    "Registration Error",
                                    JOptionPane.ERROR_MESSAGE);
                        }

                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);

                    } catch (IllegalArgumentException | IllegalStateException ex) {
                        JOptionPane.showMessageDialog(appFrame,
                                "Registration failed: " + ex.getMessage(),
                                "Registration Error",
                                JOptionPane.ERROR_MESSAGE);
                    }
                }
            });

            timer.start();

        } catch (DateTimeParseException ex) {
            JOptionPane.showMessageDialog(appFrame,
                    "Invalid date of birth. Please use YYYY-MM-DD.",
                    "Validation Error",
                    JOptionPane.WARNING_MESSAGE);

        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(appFrame, ex.getMessage(),
                    "Registration Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }


    /**
     * Method used to update a patient's personal information.
      */
    @Override
    public void updatePatientData(String name, String surname, String email, String telephone, String dob) {
        // We check the new data BEFORE sending anything. The Patient constructor checks the date and the phone number.
        //We create a NEW Patient object: the logged-in patient only changes when the server has saved the data
        if(name.isBlank() || surname.isBlank() || email.isBlank() || telephone.isBlank() || dob.isBlank()){
            JOptionPane.showMessageDialog(appFrame, "Please fill in all the fields.",
                    "Missing Data", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Patient updatedPatient;
        try {
            updatedPatient = new Patient(loggedInPatient.getPatientID(), loggedInPatient.getAssignedDoctorID(), name, surname,
                    email, LocalDate.parse(dob), telephone, loggedInPatient.getGender(), loggedInPatient.getMonitoringSessionList());
        } catch (DateTimeParseException e) {
            JOptionPane.showMessageDialog(appFrame, "Please write the date of birth as YYYY-MM-DD (for example 2003-05-20).",
                    "Invalid Date", JOptionPane.WARNING_MESSAGE);
            return;
        } catch (InvalidInputException e) {
            JOptionPane.showMessageDialog(appFrame, e.getMessage(), "Invalid Data", JOptionPane.WARNING_MESSAGE);
            return;
        }

        // First, we check if there is an existent connection between the patient and the server
        if(!ensureConnected()){
            return;
        }

        // We send the new data and wait for the answer in the background (the window does not freeze)
        try {
            String jsonRequest = patientProtocol.toJsonUpdatePatientInfo(updatedPatient);
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms
            Timer timer = new Timer(50, new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    // If the task is not finished yet, we wait for the next check
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we handle it and exit the method
                    if (task.getError() != null) {
                        handleNetworkFailure(task.getError());
                        return;
                    }

                    try {
                        // We retrieve the response from the server and deserialize it
                        String response = task.getRawResponseFromServer();

                        if (patientProtocol.fromJsonUpdatePatientInfo(response)) {
                            // The server saved the data: only now we change the logged-in patient. We use the setters (and do
                            //not replace the object) because the dashboard panel keeps a reference to this same Patient object
                            loggedInPatient.setName(updatedPatient.getName());
                            loggedInPatient.setSurname(updatedPatient.getSurname());
                            loggedInPatient.setEmail(updatedPatient.getEmail());
                            loggedInPatient.setPhoneNumber(updatedPatient.getPhoneNumber());
                            loggedInPatient.setDateOfBirth(updatedPatient.getDateOfBirth());
                            JOptionPane.showMessageDialog(appFrame, "Your personal data has been updated.",
                                    "Account Settings", JOptionPane.INFORMATION_MESSAGE);
                            showPatientMainPanel(); // refreshes the data shown in the dashboard
                        } else {
                            JOptionPane.showMessageDialog(appFrame, "Could not update your data. Please try again.",
                                    "Account Settings Error", JOptionPane.ERROR_MESSAGE);
                        }
                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    } catch (IllegalArgumentException | IllegalStateException ex) { // the server answered ERROR
                        JOptionPane.showMessageDialog(appFrame, "Could not update your data: " + ex.getMessage(),
                                "Account Settings Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();

        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(appFrame, ex.getMessage(), "Account Settings Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * These 2 functions are used to show the user the "My doctor" or "Find a doctor" panel.
      */
    @Override
    public void getAvailableDoctorSearch(){
        if(loggedInPatient == null){
            return;
        }
        // First, we check if there is an existent connection between the patient and the server
        if(!ensureConnected()){
            return;
        }
        /*
        Try-catch block that generates a message (jsonRequest), which is used to implement the appropriate method of
        NetworkService that returns an object of NetworkTask. This NetworkTask object is further used to check task
        completion.
        This block also instantiates Timer, in order to check every 50 milliseconds whether the task of, in this case,
        listing all the available doctors so a patient can choose one, is finished or not and acts based on this.
         */
        try {
            // We create the serialize retrieve available doctors list JSON request
            String jsonRequest = patientProtocol.toJsonGetDoctors();

            // Start the background network task on NetworkService --> prevents overlapping requests
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms
            Timer timer = new Timer(50, new java.awt.event.ActionListener() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    // If the task is finished, we exit the method
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling (counting) once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we show a message and exit the method
                    if (task.getError() != null) {
                        handleNetworkFailure(task.getError()); // connection lost: see handleNetworkFailure
                        return;
                    }

                    // We retrieve a response form the server
                    try {
                        String response = task.getRawResponseFromServer();
                        // We deserialize the response obtained from the server and store it in a String

                        List<Doctor> availableDoctors = patientProtocol.fromJsonGetDoctors(response);
                        // NOTE: local variables references from an inner class must be final or effectively final

                        // We call the method that shows the panel that lists all the available doctors
                        showDoctorSearchPanel(availableDoctors);

                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    } catch (IllegalArgumentException | IllegalStateException ex) {
                        JOptionPane.showMessageDialog(appFrame,
                                "Retrieval of available doctors failed: " + ex.getMessage(),
                                "Retrieve Available Doctors Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(
                    appFrame,
                    ex.getMessage(),
                    "Retrieve Available Doctors Error",
                    JOptionPane.ERROR_MESSAGE
            );
        }
    }

    /**
     * Method used to assign a doctor to a patient.
     * @param doctorID ID of the doctor the patient chose.
     */
    @Override
    public void assignDoctorToPatient(int doctorID){
        // First, we check if there is an existent connection between the patient and the server
        if(!ensureConnected()){
            return;
        }
        /*
        Try-catch block that generates a message (jsonRequest), which is used to implement the appropriate method of
        NetworkService that returns an object of NetworkTask. This NetworkTask object is further used to check task
        completion.
        This block also instantiates Timer, in order to check every 50 milliseconds whether the task of, in this case,
        assigning a selected Doctor to the logged in patient, is finished or not and acts based on this.
         */
        try {
            // We create the serialize assign doctor to patient JSON request passing as parameter the ID of the logged-in patient and the ID of the chosen doctor
            String jsonRequest = patientProtocol.toJsonChooseDoctor(loggedInPatient.getPatientID(), doctorID);

            // Start the background network task on NetworkService --> prevents overlapping requests
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms
            Timer timer = new Timer(50, new java.awt.event.ActionListener() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    // If the task is finished, we exit the method
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling (counting) once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we show a message and exit the method
                    if (task.getError() != null) {
                        handleNetworkFailure(task.getError()); // connection lost: see handleNetworkFailure
                        return;
                    }

                    // We retrieve a response form the server
                    try {
                        // The response is either "OK" or "ERROR"
                        String response = task.getRawResponseFromServer();

                        // We deserialize the response obtained from the server and store it in a String
                        boolean isDoctorChosenAssigned = patientProtocol.fromJsonChooseDoctor(response);
                        // NOTE: local variables references from an inner class must be final or effectively final
                        if (isDoctorChosenAssigned) {
                            // Only now (the server confirmed it) the patient has this doctor
                            loggedInPatient.setAssignedDoctorID(doctorID);
                            JOptionPane.showMessageDialog(
                                    appFrame,
                                    "Doctor successfully assigned!\nYour doctor will review your signs, symptoms and recordings.",
                                    "Doctor Assignation Complete",
                                    JOptionPane.INFORMATION_MESSAGE
                            );
                            showPatientMainPanel(); // the button of the dashboard changes to "My doctor"
                        } else {
                            JOptionPane.showMessageDialog(
                                    appFrame,
                                    "Could not complete doctor assignation. Please try again.",
                                    "Doctor's Assignation Error",
                                    JOptionPane.ERROR_MESSAGE
                            );
                        }

                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    }
                    catch (IllegalArgumentException | IllegalStateException ex) {
                        JOptionPane.showMessageDialog(appFrame, "Doctor assignation failed: " + ex.getMessage(),
                                "Doctor's Assignation Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(
                    appFrame,
                    ex.getMessage(),
                    "Doctor's Assignation Error",
                    JOptionPane.ERROR_MESSAGE
            );
        }
        // NOTE: the assigned doctor is changed inside the Timer, when the server has confirmed the assignation
    }

    /**
     * Method that shows the data of the patient's assigned doctor ("My doctor" button).
     * The server sends the list of approved doctors (GET_DOCTORS) and we take the one whose ID is the assigned doctor of
     * the patient. In this way we do not need a new action in the protocol.
     */
    @Override
    public void getAssignedDoctorDetails(){
        if(loggedInPatient == null){
            return;
        }
        if(loggedInPatient.getAssignedDoctorID() <= 0){ // no doctor yet: we show the list of doctors instead
            getAvailableDoctorSearch();
            return;
        }
        // First, we check if there is an existent connection between the patient and the server
        if(!ensureConnected()){
            return;
        }

        /*
        Try-catch block that generates a message (jsonRequest), which is used to implement the appropriate method of
        NetworkService that returns an object of NetworkTask. This NetworkTask object is further used to check task
        completion.
        This block also instantiates Timer, in order to check every 50 milliseconds whether the task of, in this case,
        retrieving the assigned Doctor of a patient, is finished or not and acts based on this.
         */
        try {
            // We create the toJson retrieve doctors list JSON request
            String jsonRequest = patientProtocol.toJsonGetDoctors();
            // Start the background network task on NetworkService --> prevents overlapping requests
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms
            Timer timer = new Timer(50, new java.awt.event.ActionListener() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    // If the task is finished, we exit the method
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling (counting) once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we show a message and exit the method
                    if (task.getError() != null) {
                        JOptionPane.showMessageDialog(
                                appFrame,
                                "Error communicating with server: " + task.getError().getMessage(),
                                "Network Error",
                                JOptionPane.ERROR_MESSAGE
                        );
                        return;
                    }

                    // We retrieve a response form the server
                    try {
                        String response = task.getRawResponseFromServer();

                        // We deserialize the response obtained from the server and store it in an object of Doctor
                        List<Doctor> allDoctors= patientProtocol.fromJsonGetDoctors(response);
                        Doctor assignedDoctor = null;
                        for(Doctor doctor : allDoctors){
                            if(doctor.getDoctorID() == loggedInPatient.getAssignedDoctorID()){
                                assignedDoctor = doctor;
                                break;
                            }
                        }
                        if (assignedDoctor == null) {
                            // The doctor is not in the list anymore (for example, the account was removed)
                            JOptionPane.showMessageDialog(appFrame,
                                    "Your doctor is not available any more. Please choose another doctor.",
                                    "My Doctor", JOptionPane.WARNING_MESSAGE);
                            showDoctorSearchPanel(allDoctors);
                            return;
                        }
                        showAssignedDoctorDetailsPanel(assignedDoctor);

                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    } catch (IllegalArgumentException | IllegalStateException ex) { // the server answered ERROR
                        JOptionPane.showMessageDialog(appFrame, "Could not load your doctor: " + ex.getMessage(),
                                "My Doctor Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();

        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(
                    appFrame,
                    ex.getMessage(),
                    "Retrieve Assigned Doctor Error",
                    JOptionPane.ERROR_MESSAGE
            );
        }
    }

    /**
     * Method that disconnects the client by closing the connection.
     */
    @Override
    public void disconnect(){
        // A finished recording that was not sent would be lost: we ask first
        if(hasRecordingWaitingToBeSent()){
            int option = JOptionPane.showConfirmDialog(appFrame,
                    "Your last recording has not been sent to the hospital.\nIf you log out now, it will be lost. Log out anyway?",
                    "Recording Not Sent", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if(option != JOptionPane.YES_OPTION){
                return;
            }
        }
        resetMonitoringWorkflow();

        // We close the TCP connection
        try {
            if (patientServerConnection != null) {
                patientServerConnection.close();
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        loggedInPatient = null;
        patientMainPanel = null; // we reset the main panel patient field so a different patient logging in later does not reuse the previous patient's panel instance
        showLoginPanel();
    }

    /**
     * Method that stores the completed patient's signs and symptoms questionnaire locally and redirects the patient to
     * the signal acquisition selection panel.
     * The questionnaire is NOT sent now: after the recording, the three things are sent together, in this order:
     * questionnaire (SUBMIT_SIGNS_AND_SYMPTOMS) -> monitoring session (SUBMIT_MONITORING_SESSION, it needs the ID of the
     * questionnaire) -> 60 blocks of frames (SUBMIT_MONITORING, they need the ID of the session).
     * See submitMonitoringWorkflow().
     * @param signsAndSymptomsQuestionnaire completed questionnaire
     */
    @Override
    public void registerSignsAndSymptoms(SignsAndSymptoms signsAndSymptomsQuestionnaire){
        // Guard clauses
        Objects.requireNonNull(signsAndSymptomsQuestionnaire, "The questionnaire cannot be null");
        if (loggedInPatient == null) {
            throw new IllegalStateException("There is no logged-in patient");
        }
        if (signsAndSymptomsQuestionnaire.getPatientID() != loggedInPatient.getPatientID()) {
            throw new IllegalArgumentException("The questionnaire must belong to the logged-in patient");
        }
        if (signsAndSymptomsQuestionnaire.getSignsAndSymptomsID() != null) {
            throw new IllegalArgumentException("The questionnaire already has an assigned ID");
        }

        //store the questionnaire locally
        currentSignsAndSymptoms = signsAndSymptomsQuestionnaire;

        //continue to the signal selection stage
        showChooseSignalToMonitorPanel();

        // NOTE: this method is very simple because the operation that performs is entirely local and synchronous (itis performed in the Swing thread)
    }

    /**
     * Starts the acquisition of the physiological signals selected by the patient for the current monitoring session.
     */
    @Override
    public void startMonitoring() {
        // Guard clauses
        if(loggedInPatient == null || currentMonitoringSession == null || currentSignsAndSymptoms == null){
            JOptionPane.showMessageDialog(appFrame,
                    "The monitoring session has not been initialized correctly.",
                    "Monitoring Error",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        MonitoringState currentState = currentMonitoringSession.getMonitoringState();

        // We only allow starting a new monitoring or retrying a previously failed acquisition
        if(currentState != MonitoringState.PENDING_MONITORING && currentState != MonitoringState.FAILED_MONITORING){
            return;
        }

        // We also prevent simultaneous acquisitions
        if (monitoringService.isAcquisitionThreadAlive()) {
            return;
        }

        try{
            // Determine which physiological signals will be acquired
            int[] channelsToAcquire = getChannelsToAcquire(currentMonitoringSession.getSignalMeasured());

            // Initialize the corresponing monitoring attributes
            currentRecordedFrames = null;
            totalConfirmedBlocksCounter = 0;
            isCancellationRequested = false;
            currentMonitoringSession.setStartTime(null);
            currentMonitoringSession.setEndTime(null);

            // Update the GUI
            startCancelMonitoringPanel.setStartButtonEnabled(false);
            startCancelMonitoringPanel.setCancelButtonEnabled(true);
            startCancelMonitoringPanel.updateElapsedDisplay(0);
            startCancelMonitoringPanel.updateMonitoringStatus("Starting physiological signal acquisition... Let's go!");
            startCancelMonitoringPanel.updateFramesInformation("Target frames: " + DESIRED_FRAMES);

            // Register the time at which the monitoring is started
            // NOTE: we use LocalDateTime because the hospital must know when the patient's monitoring session took place.
            //However, System.nanoTime() is more appropriate for calculating how much time has elapsed
            currentMonitoringSession.setStartTime(LocalDateTime.now());
            acquisitionStartTime = System.nanoTime();

            // Start the actual monitoring
            monitoringService.startMonitoring(BITALINO_MAC_ADDRESS, SAMPLING_FREQUENCY_HZ, channelsToAcquire, DESIRED_FRAMES);

            // Update the monitoring state internally
            currentMonitoringSession.setMonitoringState(MonitoringState.IN_PROGRESS_MONITORING);
            startCancelMonitoringPanel.updateMonitoringStatus("Monitoring in progress...");

            // We periodically check the acquisition thread
            acquisitionPollTimer = new Timer(250, new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    pollAcquisitionProgress();
                }
            });
            acquisitionPollTimer.start();
        } catch (IllegalArgumentException | IllegalStateException ex){
            stopAcquisitionPollTimer();
            currentMonitoringSession.setMonitoringState(MonitoringState.FAILED_MONITORING);
            currentMonitoringSession.setEndTime(LocalDateTime.now());
            startCancelMonitoringPanel.setStartButtonEnabled(true);
            startCancelMonitoringPanel.setCancelButtonEnabled(true);
            startCancelMonitoringPanel.updateMonitoringStatus("Could not start monitoring");
            JOptionPane.showMessageDialog(appFrame,
                    "Could not start monitoring: " + ex.getMessage(),
                    "Monitoring Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * Method that determines the BITalino channels corresponding to the physiological signals selected by the patient.
     * @param signalMeasured physiological signals to be acquired
     * @return array containing the selected BITalino channels
     */
    private int[] getChannelsToAcquire(SignalMeasured signalMeasured) {
        if (signalMeasured == null) {
            throw new IllegalArgumentException("The signal measured cannot be null");
        }
        switch (signalMeasured) {
            case EMG:
                int[] channelToAcquireEMG = new int[]{EMG_CHANNEL};
                return channelToAcquireEMG;

            case ECG:
                int[] channelToAcquireECG = new int[]{ECG_CHANNEL};
                return channelToAcquireECG;

            case BOTH:
                int[] channelToAcquireBOTH = new int[]{EMG_CHANNEL, ECG_CHANNEL};
                return channelToAcquireBOTH;

            default:
                throw new IllegalArgumentException("At least one physiological signal must be selected");
        }
    }

    /**
     * This method periodically checks the acquisition thread and updates the GUI.
     * Once the acquisition thread has terminated, determines whether the monitoring session was successful, failed or cancelled.
     */
    private void pollAcquisitionProgress() {
        // Calculate elapsed time in seconds
        int elapsedSeconds = (int) ((System.nanoTime() - acquisitionStartTime) / 1_000_000_000L);
        startCancelMonitoringPanel.updateElapsedDisplay(elapsedSeconds);

        // Acquisition is still running
        if (monitoringService.isAcquisitionThreadAlive()) {
            return;
        }

        // Acquisition thread has terminated
        stopAcquisitionPollTimer();
        currentMonitoringSession.setEndTime(LocalDateTime.now());

        // Handle cancellation before attempting to retrieve the frames
        if (isCancellationRequested) {
            currentMonitoringSession.setMonitoringState(MonitoringState.CANCELLED_MONITORING);
            currentRecordedFrames = null;
            currentSignsAndSymptoms = null;
            totalConfirmedBlocksCounter = 0;
            isCancellationRequested = false; // restore value back to false
            showPatientMainPanel();
            return;
        }

        try {
            // Retrieve the frames recorded by the acquisition task
            List<Frame> recordedFrames = monitoringService.getRecordedFrames(); // throws IllegalStateException

            // Verify that the recording is complete
            if (recordedFrames.size() != DESIRED_FRAMES) {
                throw new IllegalStateException(
                        "Expected " + DESIRED_FRAMES + " frames but received " + recordedFrames.size());
            }

            // Preserve the complete recording locally. Therefore, if an exception occurs while communicating with the
            //hospital server, the patient will not have to repeat the 10-minute acquisition
            //However, closing the application would lose the locally-stored recording
            currentRecordedFrames = recordedFrames;

            // Update the monitoring session state
            currentMonitoringSession.setMonitoringState(MonitoringState.PENDING_SUBMISSION);

            JOptionPane.showMessageDialog(appFrame,
                    "Physiological signal acquisition completed successfully.\n" +
                            "Your recording is ready to be submitted.",
                    "Acquisition Completed",
                    JOptionPane.INFORMATION_MESSAGE);

            // Navigate to the panel that sends the recording to the hospital
            showMonitoringSubmissionPanel();

        } catch (IllegalStateException ex) {
            currentMonitoringSession.setMonitoringState(MonitoringState.FAILED_MONITORING);
            currentRecordedFrames = null;
            startCancelMonitoringPanel.updateMonitoringStatus("Monitoring failed");
            startCancelMonitoringPanel.updateFramesInformation("A complete recording could not be obtained.");

            // Allow the patient to retry acquisition or cancel
            startCancelMonitoringPanel.setStartButtonEnabled(true);
            startCancelMonitoringPanel.setCancelButtonEnabled(true);

            JOptionPane.showMessageDialog(appFrame,
                    "Monitoring failed: " + ex.getMessage() + "\n\nPlease check that the BITalino is switched on, charged and " +
                            "paired with this computer, and press Start Monitoring again.",
                    "Monitoring Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * Cancels the current monitoring workflow. If acquisition is running, requests its termination and waits asynchronously
     * until the acquisition thread has finished.
     */
    @Override
    public void cancelMonitoring() {
        // Guard clauses
        if (currentMonitoringSession == null) {
            return;
        }

        // The patient has clicked Cancel button in StartCancelMonitoringPanel
        MonitoringState currentState = currentMonitoringSession.getMonitoringState();
        if(currentState == MonitoringState.PENDING_SUBMISSION || currentState == MonitoringState.COMPLETED_MONITORING){
            return; // we don't allow the discarding of a pending submission (which is a finished monitoring) or a
            // completed monitoring (which is the case in which the monitoring has been successfully acknowledged by the server)
        }
        // Prevent repeated cancellation requests
        if (isCancellationRequested) {
            return;
        }

        // Ask the patient to confirm the cancellation
        int selectedOption = JOptionPane.showConfirmDialog(appFrame,
                "Are you sure you want to cancel the monitoring session?\n" +
                        "The questionnaire and any recorded signals will be discarded.",
                "Cancel Monitoring",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE);
        if (selectedOption != JOptionPane.YES_OPTION) {
            return;
        }

        /// Cancellation DURING the monitoring
        if (currentMonitoringSession.getMonitoringState() == MonitoringState.IN_PROGRESS_MONITORING) {
            isCancellationRequested = true;
            startCancelMonitoringPanel.setStartButtonEnabled(false);
            startCancelMonitoringPanel.setCancelButtonEnabled(false);
            startCancelMonitoringPanel.updateMonitoringStatus("Cancelling monitoring. Please wait...");

            try {
                if (monitoringService.isAcquisitionThreadAlive()) {
                    monitoringService.stopMonitoring();
                }

            } catch (IllegalStateException ex) {
                // The thread may have terminated between checking its status and requesting cancellation
                if (monitoringService.isAcquisitionThreadAlive()) {
                    isCancellationRequested = false;
                    startCancelMonitoringPanel.setCancelButtonEnabled(true);
                    startCancelMonitoringPanel.updateMonitoringStatus("Monitoring in progress...");
                    JOptionPane.showMessageDialog(appFrame,
                            "Could not cancel monitoring: " + ex.getMessage(),
                            "Monitoring Error",
                            JOptionPane.ERROR_MESSAGE);
                }
            }

            // We don't stop the polling timer here. It must detect when the acquisition thread terminates.
            return;
        }

        // Once the acquisition thread has terminated, we set the monitoring state to cancel and return to the patient dashboard
        currentMonitoringSession.setMonitoringState(MonitoringState.CANCELLED_MONITORING);
        currentRecordedFrames = null;
        currentSignsAndSymptoms = null;
        totalConfirmedBlocksCounter = 0;
        stopAcquisitionPollTimer();
        showPatientMainPanel(); // patient dashboard
    }

    /**
     * This method stops the Swing timer responsible for periodically checking the acquisition thread.
     * We use this method when the monitoring (acquisition) finishes, when the acquisition fails to start or when the patient
     * cancels before acquisition.
     */
    private void stopAcquisitionPollTimer() {
        if (acquisitionPollTimer != null) {
            acquisitionPollTimer.stop();
            acquisitionPollTimer = null;
        }
    }


    // MONITORING SUBMISSION (the finished recording is sent to the hospital)

    /**
     * @return true if there is a finished recording (60,000 frames) that has not been completely sent to the hospital
     */
    private boolean hasRecordingWaitingToBeSent(){
        return currentMonitoringSession != null && currentRecordedFrames != null
                && currentMonitoringSession.getMonitoringState() == MonitoringState.PENDING_SUBMISSION;
    }

    /**
     * Forgets the current questionnaire, monitoring session and recorded frames (for example, after a successful
     * submission, when the patient discards a recording or logs out).
     */
    private void resetMonitoringWorkflow(){
        currentSignsAndSymptoms = null;
        currentMonitoringSession = null;
        currentRecordedFrames = null;
        totalConfirmedBlocksCounter = 0;
        isCancellationRequested = false;
        isSubmissionInProgress = false;
        monitoringSubmissionPanel = null;
    }

    /**
     * Decides what the patient sees after a successful login. If this same patient has a finished recording that was
     * not sent (for example, because the connection was lost while sending it), the submission panel is shown.
     * A recording of another patient is deleted: nobody can send the data of another patient.
     */
    private void continueAfterLogin(){
        if(currentMonitoringSession != null && currentMonitoringSession.getPatientID() != loggedInPatient.getPatientID()){
            resetMonitoringWorkflow();
        }
        if(hasRecordingWaitingToBeSent()){
            JOptionPane.showMessageDialog(appFrame,
                    "You have a recording that has not been sent to the hospital yet.\nYou can send it now.",
                    "Recording Waiting", JOptionPane.INFORMATION_MESSAGE);
            showMonitoringSubmissionPanel();
            return;
        }
        showPatientMainPanel();
    }

    /**
     * This method displays the submission panel associated with a successfully recorded monitoring session that is pending submission.
     * The panel displays the monitoring information and the number of physiological signal blocks already confirmed by the server.
     */
    @Override
    public void showMonitoringSubmissionPanel() {
        // Guard clauses
        if (loggedInPatient == null) {
            throw new IllegalStateException("No patient is currently logged in");
        }

        if (currentMonitoringSession == null || currentSignsAndSymptoms == null || currentRecordedFrames == null) {
            throw new IllegalStateException("There is no monitoring session pending submission");
        }

        if (currentMonitoringSession.getMonitoringState() != MonitoringState.PENDING_SUBMISSION) {
            throw new IllegalStateException("The monitoring session is not pending submission");
        }

        if (currentRecordedFrames.size() != DESIRED_FRAMES) {
            throw new IllegalStateException("The physiological signal recording is incomplete");
        }

        if (isSubmissionInProgress) {
            return;
        }

        // Create the monitoring submission panel
        monitoringSubmissionPanel = new MonitoringSubmissionPanel(currentMonitoringSession, currentRecordedFrames.size(),
                SAMPLING_FREQUENCY_HZ, TOTAL_BLOCKS, this);

        // Show the blocks confirmed in the last attempt (a new attempt starts again from block 0, because the server
        //deletes an unfinished recording)
        monitoringSubmissionPanel.updateSubmissionProgress(totalConfirmedBlocksCounter);

        // Display the panel
        if (appFrame != null) {
            appFrame.addCard(monitoringSubmissionPanel, "MONITORING_SUBMISSION");
            appFrame.showScreen("MONITORING_SUBMISSION");
        }
    }
    /**
     * Sends everything to the hospital after a successful recording ("Submit Monitoring" button), in 3 steps:
     * 1. SUBMIT_SIGNS_AND_SYMPTOMS: the questionnaire. The server answers with its ID.
     * 2. SUBMIT_MONITORING_SESSION: the session (questionnaire ID, signal, start and end time). The server answers with
     *    the ID of the session.
     * 3. SUBMIT_MONITORING: the 60 blocks of 1000 frames, one by one. The server answers OK or ERROR to every block.
     * The order is forced by the database: the session needs the ID of the questionnaire and the blocks need the ID of
     * the session. If a step fails, the recording is kept and "Retry Submission" continues from the step that failed
     * (a step that already has its ID is not sent again). The blocks always start again from block 0, because the
     * server deletes an unfinished recording.
     */
    @Override
    public void submitMonitoringWorkflow(){
        // Guard clauses
        if(!hasRecordingWaitingToBeSent() || monitoringSubmissionPanel == null || currentSignsAndSymptoms == null){
            return;
        }
        if(isSubmissionInProgress || networkService.isNetworkThreadAlive()){ // it is already being sent
            return;
        }
        // First, we check if there is an existent connection between the patient and the server
        if(!ensureConnected()){
            return;
        }
        isSubmissionInProgress = true;
        monitoringSubmissionPanel.setSubmissionInProgress(true);

        if(currentSignsAndSymptoms.getSignsAndSymptomsID() == null){
            submitSignsAndSymptoms(); // step 1 (then 2 and 3)
        } else if(currentMonitoringSession.getMonitoringSessionID() == null){
            submitMonitoringSession(); // step 2 (then 3): the questionnaire was sent in a previous attempt
        } else{
            submitSignalBlocks(); // step 3: the questionnaire and the session were sent in a previous attempt
        }
    }

    /**
     * Step 1 of the submission: sends the questionnaire. Its ID is stored in the questionnaire AND in the monitoring
     * session (the session needs it in step 2).
     */
    private void submitSignsAndSymptoms(){
        monitoringSubmissionPanel.updateSubmissionStatus("Sending your signs and symptoms questionnaire...");
        try {
            String jsonRequest = patientProtocol.toJsonSignsAndSymptoms(currentSignsAndSymptoms);
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms
            Timer timer = new Timer(50, new java.awt.event.ActionListener() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    // If the task is finished, we exit the method
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling (counting) once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we show a message and exit the method
                    if (task.getError() != null) {
                        JOptionPane.showMessageDialog(
                                appFrame,
                                "Error communicating with server: " + task.getError().getMessage(),
                                "Network Error",
                                JOptionPane.ERROR_MESSAGE
                        );
                        return;
                    }

                    // We retrieve a response form the server
                    try {
                        String response = task.getRawResponseFromServer();
                        // We deserialize the response obtained from the server and store it in a SignsAndSymptoms object
                        int signsAndSymptomsID = patientProtocol.fromJsonSignsAndSymptoms(response);
                        // NOTE: local variables references from an inner class must be final or effectively final

                        currentSignsAndSymptoms.setSignsAndSymptomsID(signsAndSymptomsID);
                        // We call the method that shows the choose signal to monitor panel
                        showChooseSignalToMonitorPanel();
                        showChooseSignalToMonitorPanel();

                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    } catch (IllegalArgumentException | IllegalStateException ex) {
                        JOptionPane.showMessageDialog(appFrame, "Submit signs and symptoms failed: " + ex.getMessage(),
                                "Submit Signs and Symptoms Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();

        } catch (IllegalArgumentException | IllegalStateException ex) {
            submissionFailed(ex.getMessage());
        }
    }

    /**
     * Step 2 of the submission: sends the monitoring session and stores the ID that the database gives to it.
     */
    private void submitMonitoringSession(){
        monitoringSubmissionPanel.updateSubmissionStatus("Sending the data of the monitoring session...");
        try {
            String jsonRequest = patientProtocol.toJsonMonitoringSession(currentMonitoringSession);
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms (the window does not freeze)
            Timer timer = new Timer(50, new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    // If the task is not finished yet, we wait for the next check
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we handle it and exit the method
                    if (task.getError() != null) {
                        handleNetworkFailure(task.getError());
                        return;
                    }

                    try {
                        // We retrieve the response from the server and deserialize the generated ID
                        String response = task.getRawResponseFromServer();
                        int signsAndSymptomsID = patientProtocol.fromJsonSignsAndSymptoms(response);

                        currentSignsAndSymptoms.setSignsAndSymptomsID(signsAndSymptomsID);
                        currentMonitoringSession.setSignsAndSymptomsID(signsAndSymptomsID);
                        submitMonitoringSession(); // step 2
                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                        submissionFailed("The answer of the server was not valid.");
                    } catch (IllegalArgumentException | IllegalStateException ex) { // the server answered ERROR
                        submissionFailed("The hospital did not accept the questionnaire: " + ex.getMessage());
                    }
                }
            });
        timer.start();

    } catch (IllegalArgumentException | IllegalStateException ex) {
        submissionFailed(ex.getMessage());
    }
}

    /**
     * Step 3 of the submission: sends the 60 blocks in a background thread (NetworkTask) and shows the progress.
     */
    private void submitSignalBlocks(){
        try {
            int[] channelsToAcquire = getChannelsToAcquire(currentMonitoringSession.getSignalMeasured());
            List<String> blocks = patientProtocol.toJsonMonitoring(currentMonitoringSession.getMonitoringSessionID(),
                    SAMPLING_FREQUENCY_HZ, channelsToAcquire, currentRecordedFrames);
            NetworkTask task = networkService.submitMonitoring(blocks);

            totalConfirmedBlocksCounter = 0;
            monitoringSubmissionPanel.updateSubmissionProgress(0);
            monitoringSubmissionPanel.updateSubmissionStatus("Sending the physiological signals...");

            // We check the background thread every 100 ms to update the progress bar
            submissionPollTimer = new Timer(100, new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    totalConfirmedBlocksCounter = task.getConfirmedBlocksCounter();
                    if (monitoringSubmissionPanel != null) {
                        monitoringSubmissionPanel.updateSubmissionProgress(totalConfirmedBlocksCounter);
                    }
                    if (!task.isFinished()) {
                        return;
                    }
                    submissionPollTimer.stop();
                    submissionPollTimer = null;

                    if (task.getError() != null) { // connection lost while sending: the recording is kept
                        handleNetworkFailure(task.getError());
                        return;
                    }
                    if (totalConfirmedBlocksCounter == blocks.size()) {
                        submissionCompleted();
                    } else { // the server answered ERROR to one block: its "info" explains why
                        submissionFailed("The hospital did not accept part " + (totalConfirmedBlocksCounter + 1) + " of "
                                + blocks.size() + " of the recording: " + patientProtocol.fromJsonInfo(task.getRawResponseFromServer()));
                    }
                }
            });
            submissionPollTimer.start();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            submissionFailed(ex.getMessage());
        }
    }

    /**
     * The server confirmed the 60 blocks: the questionnaire, the session and the signals are saved in the hospital.
     */
    private void submissionCompleted(){
        currentMonitoringSession.setMonitoringState(MonitoringState.COMPLETED_MONITORING);
        if (monitoringSubmissionPanel != null) {
            monitoringSubmissionPanel.showSubmissionSuccess(); // the panel stays, with "Back to Dashboard" enabled
        }
        JOptionPane.showMessageDialog(appFrame,
                "Your questionnaire and your recording have been sent to the hospital successfully.\n" +
                        "Your doctor can now review them.",
                "Monitoring Submitted", JOptionPane.INFORMATION_MESSAGE);
        resetMonitoringWorkflow(); // frees the memory of the 60,000 frames
    }

    /**
     * The submission failed, but the recording is kept: the patient can press "Retry Submission".
     * @param reason explanation for the patient
     */
    private void submissionFailed(String reason){
        isSubmissionInProgress = false;
        if(monitoringSubmissionPanel != null){
            monitoringSubmissionPanel.showSubmissionFailure("Not sent: " + reason);
        }
        JOptionPane.showMessageDialog(appFrame, reason + "\n\nYour recording has been kept. You can try again.",
                "Monitoring Not Submitted", JOptionPane.ERROR_MESSAGE);
    }

    /**
     * Method that sends a request message to the server and retrieves all the MonitoringSession objects associated
     * to a patient.
     */
    @Override
    public void getMedicalReports(){
        // First, we check if there is an existent connection between the patient and the server
        if(!ensureConnected()){
            return;
        }

        /*
        Try-catch block that generates a message (jsonRequest), which is used to implement the appropriate method of
        NetworkService that returns an object of NetworkTask. This NetworkTask object is further used to check task
        completion.
        This block also instantiates Timer, in order to check every 50 milliseconds whether the task of, in this case,
        retrieving the MonitoringSessions of a patient, is finished or not and acts based on this.
         */
        try {
            // We create the serialize monitoring session JSON request passing as parameter the ID of the logged-in patient
            String jsonRequest = patientProtocol.toJsonGetMonitoringSessions(loggedInPatient.getPatientID());

            // Start the background network task on NetworkService --> prevents overlapping requests
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms
            Timer timer = new Timer(50, new java.awt.event.ActionListener() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    // If the task is finished, we exit the method
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling (counting) once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we show a message and exit the method
                    if (task.getError() != null) {
                        handleNetworkFailure(task.getError()); // connection lost: see handleNetworkFailure
                        return;
                    }

                    // We retrieve a response form the server
                    try {
                        String response = task.getRawResponseFromServer();

                        // We deserialize the response obtained from the server and store it in a list of MonitoringSession objects
                        List<MonitoringSession> monitoringSessionsOfPatient= patientProtocol.fromJsonGetMonitoringSessions(response);
                        // NOTE: local variables references from an inner class must be final or effectively final

                        // We call the method that shows the panel that lists all the monitoring sessions associated to the logged-in patient
                        showMedicalReportsPanel(monitoringSessionsOfPatient);

                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    }
                    catch (IllegalArgumentException | IllegalStateException ex) {
                        JOptionPane.showMessageDialog(appFrame, "Retrieval of monitoring sessions failed: " + ex.getMessage(),
                                "Retrieve Monitoring Sessions Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();
        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(appFrame,
                    ex.getMessage(),
                    "Retrieve Monitoring Sessions Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * Method that retrieves the signs and symptoms questionnaires associated with the patient's monitoring sessions
     * before exporting the PDF.
     * @param sessionsToBeExportedAsPDF list of the selected monitoring sessions
     */
    @Override
    public void exportSessionsAsPDF(List<MonitoringSession> sessionsToBeExportedAsPDF){
        // Guard clauses
        // First, we check if there are any sessions in the list received as parameter
        if (sessionsToBeExportedAsPDF == null || sessionsToBeExportedAsPDF.isEmpty()) {
            JOptionPane.showMessageDialog(
                    appFrame,
                    "No sessions selected for export.",
                    "Warning",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (loggedInPatient == null) {
            return;
        }
        if (!ensureConnected()) {
            return;
        }

        // Preserve the patient and selected sessions associated with this request
        Patient patientRequestingExport = loggedInPatient;
        List<MonitoringSession> selectedSessions = new ArrayList<>(sessionsToBeExportedAsPDF);

        try {
            // Generate the request to retrieve the patient's questionnaires
            String jsonRequest = patientProtocol.toJsonGetSignsAndSymptomsQuestionnaires(patientRequestingExport.getPatientID());

            // Start the background network operation
            NetworkTask task = networkService.submitSingleMessage(jsonRequest);

            // We create a Timer object that will check task completion every 50 ms (the window does not freeze)
            Timer timer = new Timer(50, new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    // If the task is not finished yet, we wait for the next check
                    if (!task.isFinished()) {
                        return;
                    }
                    // Stop polling once the task is done
                    ((Timer) e.getSource()).stop();

                    // If the task failed (transport / socket-level errors), we handle it and exit the method
                    if (task.getError() != null) {
                        handleNetworkFailure(task.getError());
                        return;
                    }

                    // Ensure that the original patient is still logged in
                    if (loggedInPatient != patientRequestingExport) {
                        return;
                    }

                    try {
                        // We retrieve the response from the server
                        String response = task.getRawResponseFromServer();

                        // Process from JSON the questionnaires returned by the server
                        List<SignsAndSymptoms> questionnaires = patientProtocol.fromJsonGetSignsAndSymptomsQuestionnaires(response);

                        // Generate the PDF using the retrieved questionnaires
                        generateMedicalReportsPDF(selectedSessions, questionnaires);

                    } catch (PatientProtocolException ex) {
                        handleProtocolException(ex);
                    } catch (IllegalArgumentException | IllegalStateException ex) {
                        JOptionPane.showMessageDialog(appFrame,
                                "Could not retrieve questionnaires: " + ex.getMessage(),
                                "Medical Reports Error",
                                JOptionPane.ERROR_MESSAGE);
                    }
                }
            });
            timer.start();

        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(appFrame,
                    ex.getMessage(),
                    "Medical Reports Error",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * This method generates a PDF containing the selected monitoring sessions and their associated signs and symptoms questionnaires.
     * @param sessionsToBeExportedAsPDF list of selected monitoring sessions
     * @param questionnaires list of questionnaires retrieved from the server
     */
    private void generateMedicalReportsPDF(List<MonitoringSession> sessionsToBeExportedAsPDF, List<SignsAndSymptoms> questionnaires) {
        // Guard clause
        if (loggedInPatient == null) { // we ensure that there is a logged-in patient
            return;
        }

        Patient patientRequestingExport = loggedInPatient;

        // Verify that every selected monitoring session has an associated signs and symptoms questionnaire
        for (MonitoringSession session : sessionsToBeExportedAsPDF) {
            boolean hasquestionnaireAssociated = false;

            for (SignsAndSymptoms questionnaire : questionnaires) {
                if (questionnaire != null && session.getPatientID() == patientRequestingExport.getPatientID() &&
                        questionnaire.getPatientID() == patientRequestingExport.getPatientID() && session.getSignsAndSymptomsID() != null &&
                        session.getSignsAndSymptomsID().equals(questionnaire.getSignsAndSymptomsID())) {
                    hasquestionnaireAssociated = true;
                    break;
                }
            }

            // We don't allow to generate an incomplete medical report
            if (!hasquestionnaireAssociated) {
                JOptionPane.showMessageDialog(appFrame,
                        "The signs and symptoms questionnaire associated " +
                                "with monitoring session " +
                                session.getMonitoringSessionID() +
                                " could not be retrieved.",
                        "Incomplete Medical Report",
                        JOptionPane.ERROR_MESSAGE);
                return;
            }
        }

        // Ask the patient to choose a destination path
        JFileChooser fileChooser = new JFileChooser();
        fileChooser.setDialogTitle("Save " + patientRequestingExport.getName() + " " + patientRequestingExport.getSurname() + "'s Medical Reports as PDF");
        fileChooser.setSelectedFile(new File(patientRequestingExport.getName() + patientRequestingExport.getSurname() + "_Medical_Reports.pdf"));
        int userSelection = fileChooser.showSaveDialog(appFrame);

        // If the patient cancels the file chooser, do not export anything
        if (userSelection != JFileChooser.APPROVE_OPTION) {
            return;
        }

        // Ensure that the original patient is still logged in
        if (loggedInPatient != patientRequestingExport) {
            return;
        }

        File fileToSave = fileChooser.getSelectedFile();

        try {
            // Call the PDF generation utility
            PDFReportGenerator pdfGenerator = new PDFReportGenerator();
            pdfGenerator.generateReportsPDF(patientRequestingExport, sessionsToBeExportedAsPDF, questionnaires, fileToSave);

            // We inform the patient that the PDF was successfully generated
            JOptionPane.showMessageDialog(appFrame, "PDF successfully exported to: " + fileToSave.getAbsolutePath(),
                    "Export Successful",
                    JOptionPane.INFORMATION_MESSAGE);

        } catch (Exception ex) {
            JOptionPane.showMessageDialog(appFrame, "Error generating PDF: " + ex.getMessage(), "Export Error",
                    JOptionPane.ERROR_MESSAGE);
            ex.printStackTrace();
        }
    }


    // METHODS USED TO SHOW A PANEL

    /**
     * Method that switches the screen to the login panel.
     */
    @Override
    public void showLoginPanel(){
        LoginPanel loginPanel = new LoginPanel(this);

        if (appFrame != null) {
            appFrame.addCard(loginPanel, "LOGIN");
            appFrame.showScreen("LOGIN");
        }
    }

    /**
     * Method that switches the screen to the first step of the registration (the account registration step)
     */
    @Override
    public void showRegistrationAccountPanel(){
        RegistrationAccountPanel registrationAccountPanel = new RegistrationAccountPanel(this);

        if (appFrame != null) {
            appFrame.addCard(registrationAccountPanel, "REGISTRATION_ACCOUNT");
            appFrame.showScreen("REGISTRATION_ACCOUNT");
        }
    }

    @Override
    public void showRegisterPersonalInfoPatientPanel(){
        PatientRegistrationPersonalInfoPanel registrationPersonalInfoPanel = new PatientRegistrationPersonalInfoPanel(this);

        if (appFrame != null) {
            appFrame.addCard(registrationPersonalInfoPanel, "REGISTRATION_PERSONAL_PATIENT");
            appFrame.showScreen("REGISTRATION_PERSONAL_PATIENT");
        }
    }


    /**
     * Method that switches screens to show the one where a user can recover/change their password.
     */
    @Override
    public void showPasswordUpdatePanel(String username, String newPassword){
        PasswordUpdatePanel passwordUpdatePanel = new PasswordUpdatePanel(this);

        if (appFrame != null) {
            appFrame.addCard(passwordUpdatePanel, "UPDATE_PASSWORD");
            appFrame.showScreen("UPDATE_PASSWORD");
        }
    }

    /**
     * Method that shows the user the main panel of the patient.
     */
    @Override
    public void showPatientMainPanel(){
        if(patientMainPanel == null) {
            // We instantiate the MainPanelPatient and pass as parameter the retrieved Patient object and the PatientController
            patientMainPanel = new PatientMainPanel(loggedInPatient, PatientController.this);
        } else{
            patientMainPanel.refreshPatientData();
        }

        if (appFrame != null) {
            appFrame.addCard(patientMainPanel, "PATIENT_MAIN_DASHBOARD");
            appFrame.showScreen("PATIENT_MAIN_DASHBOARD");
        }
    }

    /**
     * Method used for showing the patient the settings panel (where they can change their personal data)
     */
    @Override
    public void showAccountSettingsPanel(){
        AccountSettingsPanel settingsPanel = new AccountSettingsPanel(loggedInPatient, this);

        if (appFrame != null) {
            appFrame.addCard(settingsPanel, "PATIENT_SETTINGS");
            appFrame.showScreen("PATIENT_SETTINGS");
        }
    }

    /**
     * Method used for showing the patient the list of available doctors out of which they can choose one.
     * @param availableDoctors list of Doctor objects.
     */
    @Override
    public void showDoctorSearchPanel(List<Doctor> availableDoctors){
        FindADoctorPanel findADoctorPanel = new FindADoctorPanel(availableDoctors, this);

        if(appFrame != null) {
            appFrame.addCard(findADoctorPanel, "FIND_DOCTOR");
            appFrame.showScreen("FIND_DOCTOR");
        }
    }

    /**
     * Method used for showing the patient the personal information of their assigned doctor.
     * @param assignedDoc Doctor object.
     */
    @Override
    public void showAssignedDoctorDetailsPanel(Doctor assignedDoc){
        MyDoctorPanel myDoctorPanel = new MyDoctorPanel(assignedDoc, this);

        if (appFrame != null) {
            appFrame.addCard(myDoctorPanel, "MY_DOCTOR");
            appFrame.showScreen("MY_DOCTOR");
        }
    }

    /**
     * Method that shows the panel of registering signs and symptoms.
     */
    @Override
    public void showRegisterSignsAndSymptomsPanel(){
        // Guard clauses
        if (monitoringService.isAcquisitionThreadAlive()){ // we prevent replacing a monitoring in progress
            JOptionPane.showMessageDialog(appFrame,
                    "A monitoring session is already in progress.",
                    "Monitoring Error",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (currentMonitoringSession != null && currentMonitoringSession.getMonitoringState() == MonitoringState.PENDING_SUBMISSION) {
            // we prevent overwriting a monitoring session that is in pending submission
            JOptionPane.showMessageDialog(appFrame,
                    "You have a monitoring session pending submission.",
                    "Pending Monitoring Session",
                    JOptionPane.WARNING_MESSAGE);
            // If there is a pending submission and the patient clicks on Register Signs, Symptoms & Signals button, we
            //redirect the patient to the corresponding submission panel rather than initiating another acquisition
            showMonitoringSubmissionPanel();
            return;
        }
        if (loggedInPatient.getAssignedDoctorID() <= 0) {
            // A patient needs a doctor before sending data: the doctor is the person who reviews it (the server checks it too)
            JOptionPane.showMessageDialog(appFrame,
                    "Before registering your signs, symptoms and signals, please choose your doctor.\n" +
                            "Your doctor is the person who will review your data.",
                    "Choose Your Doctor First",
                    JOptionPane.INFORMATION_MESSAGE);
            getAvailableDoctorSearch();
            return;
        }


        // Whenever the patient starts a completely new monitoring session from the dashboard, we discard the previous
        // draft. Therefore:
        // Initialize a new monitoring workflow
        currentSignsAndSymptoms = null;
        currentMonitoringSession = null;
        currentRecordedFrames = null;
        totalConfirmedBlocksCounter = 0;
        isCancellationRequested = false;
        RegisterSignsAndSymptomsPanel registerSignsAndSymptomsPanel = new RegisterSignsAndSymptomsPanel(loggedInPatient, this); // this refers
        //to the current PatientController object. We can pass our controller as the argument because it implements the
        //PatientActions interface

        if(appFrame !=null){
            appFrame.addCard(registerSignsAndSymptomsPanel, "REGISTER_SIGNS_AND_SYMPTOMS"); // a card allows several panels
            //to occupy the same display area, while only one is visible at a time (it is like a small tab)
            appFrame.showScreen("REGISTER_SIGNS_AND_SYMPTOMS");
        }
    }

    /**
     * Displays the screen where the patient is shown all the MonitoringSession objects associated to them.
     *
     * @param monitoringSessions list of MonitoringSession objects whose patientID coincides with the ID of the logged-in patient.
     */
    @Override
    public void showMedicalReportsPanel(List<MonitoringSession> monitoringSessions) {
        MedicalReportsPanel medicalReportsPanel = new MedicalReportsPanel(monitoringSessions, this);

        if (appFrame != null) {
            appFrame.addCard(medicalReportsPanel, "MEDICAL_REPORTS");
            appFrame.showScreen("MEDICAL_REPORTS");
        }
    }

    /**
     * Displays the panel where the patient selects which physiological signal(s) to monitor (ECG, EMG, or BOTH).
     */
    @Override
    public void showChooseSignalToMonitorPanel() {
        // Guard clause
        if (currentSignsAndSymptoms == null) {
            throw new IllegalStateException("The signs and symptoms questionnaire must be completed first");
        }

        ChooseSignalToMonitorPanel chooseSignalPanel = new ChooseSignalToMonitorPanel(this);

        if (appFrame != null) {
            appFrame.addCard(chooseSignalPanel, "CHOOSE_SIGNAL_TO_MONITOR");
            appFrame.showScreen("CHOOSE_SIGNAL_TO_MONITOR");
        }
    }

    /**
     * Method that displays the panel where the patient can start or cancel the physiological signal acquisition (monitoring).
     * @param signalMeasured type of physiological signal/s to acquire.
     */
    @Override
    public void showStartCancelMonitoringPanel(SignalMeasured signalMeasured){
        // Guard clauses
        if (loggedInPatient == null) {
            throw new IllegalStateException("No patient is currently logged in");
        }

        if (currentSignsAndSymptoms == null) {
            throw new IllegalStateException("The questionnaire must be completed first");
        }
        if (signalMeasured == null || signalMeasured == SignalMeasured.NONE) {
            throw new IllegalArgumentException("A valid physiological signal must be selected");
        }
        if (currentMonitoringSession != null && currentMonitoringSession.getMonitoringState() == MonitoringState.PENDING_SUBMISSION) {
            // Prevent overwriting a recording pending submission
            throw new IllegalStateException("A monitoring session is pending submission");
        }
        if (currentMonitoringSession != null && currentMonitoringSession.getMonitoringState() == MonitoringState.IN_PROGRESS_MONITORING) {
            // Prevent replacing an ongoing monitoring session
            throw new IllegalStateException("A monitoring session is already in progress");
        }

        // Create the monitoring session LOCALLY! Its initial state is PENDING_MONITORING, as established by its constructor
        currentMonitoringSession = new MonitoringSession(loggedInPatient.getPatientID(), null); // null because the
        //questionnaire has not been sent yet: it gets its ID in step 1 of submitMonitoringWorkflow(), and the session
        //gets its own ID in step 2

        currentMonitoringSession.setSignalMeasured(signalMeasured);

        // Initialize submission-related attributes
        currentRecordedFrames = null;
        totalConfirmedBlocksCounter = 0;

        // Create the panel
        startCancelMonitoringPanel = new StartCancelMonitoringPanel(this, signalMeasured, DESIRED_FRAMES);

        // Display the panel
        if (appFrame != null) {
            appFrame.addCard(startCancelMonitoringPanel, "START_CANCEL_MONITORING_SESSION");
            appFrame.showScreen("START_CANCEL_MONITORING_SESSION");
        }
    }
}