package server.service;

import server.exceptions.StorageException;
import server.infrastructure.serverJDBC.SignsAndSymptomsManagerJDBC;
import server.model.MonitoringSession;
import server.model.Patient;
import server.model.SignsAndSymptoms;
import server.model.enums.MonitoringState;
import server.model.enums.SignalMeasured;
import server.model.MonitoringBlock;
import server.infrastructure.serverJDBC.MonitoringSessionManagerJDBC;
import server.infrastructure.serverJDBC.PatientManagerJDBC;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static server.infrastructure.protocol.ServerProtocol.ECG_CHANNEL;
import static server.infrastructure.protocol.ServerProtocol.EMG_CHANNEL;
import static server.infrastructure.protocol.ServerProtocol.FRAMES_PER_BLOCK;
import static server.infrastructure.protocol.ServerProtocol.SAMPLING_FREQUENCY;
import static server.infrastructure.protocol.ServerProtocol.TOTAL_BLOCKS;
import static server.infrastructure.protocol.ServerProtocol.TOTAL_FRAMES;

/**
 * This class is responsible for managing questionnaires, monitoring sessions, physiological recording submissions
 * and clinical information retrieval.
 */
public class MonitoringService {
    private final MonitoringSessionManagerJDBC monitoringSessionManager;
    private final SignsAndSymptomsManagerJDBC signsAndSymptomsManager;
    private final PatientManagerJDBC patientManager;
    private final SignalFileGenerator signalFileGenerator;

    // Key: monitoringSessionID
    // Value: index of the next expected block
    private final Map<Integer, Integer> nextExpectedBlocks;

    /**
     * Constructor that initializes a
     * @param monitoringSessionManager
     * @param signsAndSymptomsManager
     * @param patientManager
     * @param signalFileGenerator
     */
    public MonitoringService(MonitoringSessionManagerJDBC monitoringSessionManager, SignsAndSymptomsManagerJDBC signsAndSymptomsManager,
            PatientManagerJDBC patientManager, SignalFileGenerator signalFileGenerator) {
        this.monitoringSessionManager = Objects.requireNonNull(monitoringSessionManager);
        this.signsAndSymptomsManager = Objects.requireNonNull(signsAndSymptomsManager);
        this.patientManager = Objects.requireNonNull(patientManager);
        this.signalFileGenerator = Objects.requireNonNull(signalFileGenerator);
        this.nextExpectedBlocks = new HashMap<>();
    }


    // QUESTIONNAIRE AND MONITORING SESSION SUBMISSION

    /**
     * Inserts a signs and symptoms questionnaire into the database and returns its generated ID.
     */
    public int submitSignsAndSymptoms(int authenticatedPatientID, SignsAndSymptoms questionnaire) throws StorageException {
        Objects.requireNonNull(questionnaire);
        validatePatientOwnership(authenticatedPatientID, questionnaire.getPatientID());
        boolean isSuccessfulInsertion = signsAndSymptomsManager.insertSignsAndSymptoms(questionnaire);

        if (!isSuccessfulInsertion) {
            throw new StorageException("The questionnaire could not be inserted");
        }
        return questionnaire.getSignsAndSymptomsID();
    }


    /**
     * Inserts the information of a monitoring session into the database and returns its generated ID.
     */
    public int submitMonitoringSession(int authenticatedPatientID, MonitoringSession monitoringSession) throws StorageException {
        Objects.requireNonNull(monitoringSession);
        validatePatientOwnership(authenticatedPatientID, monitoringSession.getPatientID());

        if (monitoringSession.getMonitoringState() != MonitoringState.PENDING_SUBMISSION) {
            throw new IllegalStateException("The monitoring session is not pending submission");
        }
        SignsAndSymptoms questionnaire = signsAndSymptomsManager.getSignsAndSymptomsByID(monitoringSession.getSignsAndSymptomsID());

        if (questionnaire == null) {
            throw new IllegalArgumentException("The associated questionnaire does not exist");
        }

        validatePatientOwnership(authenticatedPatientID, questionnaire.getPatientID());
        boolean isSuccessfulInsertion = monitoringSessionManager.insertMonitoringSession(monitoringSession);

        if (!isSuccessfulInsertion) {
            throw new StorageException("The monitoring session could not be inserted");
        }
        return monitoringSession.getMonitoringSessionID();
    }



    // PHYSIOLOGICAL RECORDING SUBMISSION


    /**
     * Receives and stores one block of a monitoring recording. The recording is considered complete only when all
     * its blocks have been successfully stored.
     */
    public synchronized void submitMonitoring(int authenticatedPatientID, MonitoringBlock block) throws StorageException {
        Objects.requireNonNull(block);

        int monitoringSessionID = block.getMonitoringSessionID();
        int blockIndex = block.getBlockIndex();

        // Retrieve the associated monitoring session
        MonitoringSession monitoringSession = getExistingMonitoringSession(monitoringSessionID);

        // Validate ownership
        validatePatientOwnership(authenticatedPatientID, monitoringSession.getPatientID());

        // Validate monitoring state
        validateMonitoringState(monitoringSession);

        // Validate acquired channels
        validateChannelsMatchSignal(block.getChannelsToAcquire(), monitoringSession.getSignalMeasured());

        // Initialize a new recording when block 0 arrives
        if (blockIndex == 0) {
            startMonitoringSubmission(monitoringSession);
        }

        // Check that the recording has been initialized
        if (!nextExpectedBlocks.containsKey(monitoringSessionID)) {
            throw new IllegalStateException("The recording submission has not been initialized");
        }

        // Check the position of the received block
        int nextExpectedBlock = nextExpectedBlocks.get(monitoringSessionID);
        if (blockIndex != nextExpectedBlock) {
            throw new IllegalStateException("Expected block " + nextExpectedBlock + " but received block " + blockIndex);
        }

        try {
            // Delegate physical file writing
            signalFileGenerator.appendBlock(block);

            // Update the expected block index
            nextExpectedBlocks.put(monitoringSessionID, blockIndex + 1);

            // Complete the recording after the final block
            if (blockIndex == TOTAL_BLOCKS - 1) {
                completeMonitoringSession(monitoringSession);
            }

        } catch (StorageException e) {
            try {
                cancelIncompleteMonitoringSessionSubmission(authenticatedPatientID, monitoringSessionID);
            } catch (StorageException cancellationError) {
                e.addSuppressed(cancellationError);
            }
            throw e;
        }
    }

    /**
     * Initializes the submission of a physiological recording.
     */
    private void startMonitoringSubmission(MonitoringSession monitoringSession) throws StorageException {
        int monitoringSessionID = monitoringSession.getMonitoringSessionID();

        // Discard any previous incomplete submission
        if (nextExpectedBlocks.containsKey(monitoringSessionID)) {
            signalFileGenerator.deleteIncompleteRecording(monitoringSessionID);
            nextExpectedBlocks.remove(monitoringSessionID);
        }

        Patient patient = patientManager.getPatientByUserId(monitoringSession.getPatientID());

        if (patient == null) {
            throw new IllegalStateException("The patient associated with the session does not exist");
        }

        // Create the temporary recording file
        signalFileGenerator.createRecording(patient, monitoringSession);

        // The first expected block is block 0
        nextExpectedBlocks.put(monitoringSessionID, 0);
    }


    /**
     * Completes a monitoring session after all blocks have been successfully received and stored.
     */
    private void completeMonitoringSession(MonitoringSession monitoringSession) throws StorageException {
        int monitoringSessionID = monitoringSession.getMonitoringSessionID();
        int receivedBlocks = nextExpectedBlocks.get(monitoringSessionID);
        if (receivedBlocks != TOTAL_BLOCKS) {
            throw new IllegalStateException("The physiological recording is incomplete");
        }

        // Convert the temporary recording into the final CSV
        String recordingFileName = signalFileGenerator.completeRecording(monitoringSessionID);

        // Save the file name and update the monitoring state
        monitoringSessionManager.completeMonitoringSession(monitoringSessionID, recordingFileName);

        // Remove the completed submission from the map
        nextExpectedBlocks.remove(monitoringSessionID);
    }


    /**
     * Cancels an incomplete recording submission. The incomplete file is deleted and the monitoring session is marked as
     * failed so it can be submitted again.
     */
    public synchronized boolean cancelIncompleteMonitoringSessionSubmission(int authenticatedPatientID, int monitoringSessionID) throws StorageException {
        MonitoringSession monitoringSession = getExistingMonitoringSession(monitoringSessionID);
        validatePatientOwnership(authenticatedPatientID, monitoringSession.getPatientID());

        if (!nextExpectedBlocks.containsKey(monitoringSessionID)) {
            return false;
        }

        // Delete the incomplete recording
        signalFileGenerator.deleteIncompleteRecording(monitoringSessionID);

        // Remove the submission from the map
        nextExpectedBlocks.remove(monitoringSessionID);

        // Update the state without changing the acquisition end time
        monitoringSessionManager.concludeMonitoringSession(monitoringSessionID, monitoringSession.getEndTime(), MonitoringState.FAILED_MONITORING);
        return true;
    }



    // CLINICAL INFORMATION RETRIEVAL

    /**
     * Retrieves the completed monitoring sessions associated with a patient.
     */
    public List<MonitoringSession> getPatientMonitoringSessions(int patientID) throws StorageException {
        validatePatientExists(patientID);
        return monitoringSessionManager.getCompletedMonitoringSessionsByPatientID(patientID);
    }


    /**
     * Retrieves the questionnaires associated with completed monitoring sessions of a patient.
     */
    public List<SignsAndSymptoms> getPatientSignsAndSymptomsQuestionnaires(int patientID) throws StorageException {
        validatePatientExists(patientID);
        return signsAndSymptomsManager.getCompletedQuestionnairesByPatientId(patientID);
    }


    /**
     * Retrieves one physiological signal from a completed monitoring recording.
     */
    public int[] getMonitoringSignal(int authenticatedDoctorID, int monitoringSessionID, SignalMeasured signal) throws StorageException {
        Objects.requireNonNull(signal);

        if (signal != SignalMeasured.EMG && signal != SignalMeasured.ECG) {
            throw new IllegalArgumentException("Only EMG or ECG can be requested");
        }

        MonitoringSession monitoringSession = getExistingMonitoringSession(monitoringSessionID);
        validateDoctorAssignment(authenticatedDoctorID, monitoringSession.getPatientID());
        validateCompletedMonitoringSession(monitoringSession);

        // Check whether the requested signal was acquired
        SignalMeasured signalMeasured = monitoringSession.getSignalMeasured();

        if (signalMeasured != signal && signalMeasured != SignalMeasured.BOTH) {
            throw new IllegalArgumentException("The requested signal was not acquired");
        }

        // Retrieve the name of the recording file
        String recordingFileName = monitoringSessionManager.getRecordingFileName(monitoringSessionID);

        if (recordingFileName == null || recordingFileName.isBlank()) {
            throw new StorageException("The recording file is not available");
        }

        // Delegate physical reading of the CSV file
        return signalFileGenerator.readSignal(recordingFileName, signal);
    }


    // DOCTOR FEEDBACK
    /**
     * Saves the feedback provided by the doctor for a completed monitoring session.
     */
    public void saveDoctorFeedback(int authenticatedDoctorID, int monitoringSessionID, String feedback) throws StorageException {
        Objects.requireNonNull(feedback);

        if (feedback.isBlank()) {
            throw new IllegalArgumentException("Doctor feedback cannot be empty");
        }

        MonitoringSession monitoringSession = getExistingMonitoringSession(monitoringSessionID);
        validateDoctorAssignment(authenticatedDoctorID, monitoringSession.getPatientID());
        validateCompletedMonitoringSession(monitoringSession);
        LocalDateTime feedbackTime = LocalDateTime.now();
        monitoringSessionManager.saveDoctorFeedback(monitoringSessionID, feedback, feedbackTime);
    }


    // PRIVATE VALIDATION METHODS
    /**
     * Retrieves a monitoring session and verifies that it exists.
     */
    private MonitoringSession getExistingMonitoringSession(int monitoringSessionID) throws StorageException {
        if (monitoringSessionID <= 0) {
            throw new IllegalArgumentException("Invalid monitoring session ID");
        }

        MonitoringSession monitoringSession = monitoringSessionManager.getMonitoringSessionById(monitoringSessionID);

        if (monitoringSession == null) {
            throw new IllegalArgumentException("The monitoring session does not exist");
        }
        return monitoringSession;
    }


    /**
     * Verifies that a patient exists.
     */
    private void validatePatientExists(int patientID) throws StorageException {
        if (patientID <= 0) {
            throw new IllegalArgumentException("Invalid patient ID");
        }
        Patient patient = patientManager.getPatientByUserId(patientID);

        if (patient == null) {
            throw new IllegalArgumentException("The patient does not exist");
        }
    }


    /**
     * Verifies that the submitted information belongs to the authenticated patient.
     */
    private void validatePatientOwnership(int authenticatedPatientID, int patientID) {
        if (authenticatedPatientID <= 0 || authenticatedPatientID != patientID) {
            throw new SecurityException("The information belongs to another patient");
        }
    }


    /**
     * Verifies that the patient is assigned to the authenticated doctor.
     */
    private void validateDoctorAssignment(int authenticatedDoctorID, int patientID) throws StorageException {
        if (authenticatedDoctorID <= 0) {
            throw new SecurityException("Invalid doctor identity");
        }

        Patient patient = patientManager.getPatientByUserId(patientID);

        if (patient == null) {
            throw new IllegalArgumentException("The patient does not exist");
        }
        if (patient.getAssignedDoctorID() != authenticatedDoctorID) {
            throw new SecurityException("The patient is not assigned to this doctor");
        }
    }


    /**
     * Verifies that the monitoring session accepts physiological recording submissions.
     */
    private void validateMonitoringState(MonitoringSession monitoringSession) {
        MonitoringState monitoringState = monitoringSession.getMonitoringState();

        if (monitoringState != MonitoringState.PENDING_SUBMISSION && monitoringState != MonitoringState.FAILED_MONITORING) {
            throw new IllegalStateException("The monitoring session does not accept submissions");
        }
    }


    /**
     * Verifies that a monitoring session is completed.
     */
    private void validateCompletedMonitoringSession(MonitoringSession monitoringSession) {
        if (monitoringSession.getMonitoringState() != MonitoringState.COMPLETED_MONITORING) {
            throw new IllegalStateException("The monitoring session is not completed");
        }
    }


    /**
     * Verifies that the acquired channels correspond to the signal specified in the monitoring session.
     */
    private void validateChannelsMatchSignal(int[] channelsToAcquire, SignalMeasured signalMeasured) {
        boolean validChannels;
        switch (signalMeasured) {
            case EMG:
                validChannels = Arrays.equals(channelsToAcquire, new int[]{EMG_CHANNEL});
                break;
            case ECG: validChannels = Arrays.equals(channelsToAcquire, new int[]{ECG_CHANNEL});
                break;
            case BOTH:
                validChannels = Arrays.equals(channelsToAcquire, new int[]{EMG_CHANNEL, ECG_CHANNEL});
                break;
            default:
                validChannels = false;
                break;
        }

        if (!validChannels) {
            throw new IllegalArgumentException("The acquired channels do not match the monitoring session");
        }
    }
}