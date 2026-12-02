package server.service;

import server.exceptions.StorageException;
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
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import static server.infrastructure.protocol.ServerProtocol.ECG_CHANNEL;
import static server.infrastructure.protocol.ServerProtocol.EMG_CHANNEL;
import static server.infrastructure.protocol.ServerProtocol.FRAMES_PER_BLOCK;
import static server.infrastructure.protocol.ServerProtocol.SAMPLING_FREQUENCY;
import static server.infrastructure.protocol.ServerProtocol.TOTAL_BLOCKS;
import static server.infrastructure.protocol.ServerProtocol.TOTAL_FRAMES;

/**
 * This class is responsible for handling questionnaires, monitoring sessions, physiological signal submissions, recording
 * lifecycle and clinical data retrieval.
 **/
public class MonitoringService {

    /*
    TODO

    submitSignsAndSymptoms()
    submitMonitoringSession()

    submitMonitoring()
    completeMonitoringSession()
    cancelIncompleteMonitoringSessionSubmission()
     getPatientsMonitoringSessions()
     getPatientsSignsAndSymptomsQuestionnaires()
     getMonitoringSignal()
     saveDoctorFeedback()
     */

    private static final DateTimeFormatter FILE_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final DateTimeFormatter HEADER_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String PARTIAL_SUFFIX = ".part";

    private final Path recordingsFolder;
    private final MonitoringSessionManagerJDBC monitoringSessionManager;
    private final PatientManagerJDBC patientManager;

    /** Recordings being received now. Key: session ID + signal, for example "7-ECG" */
    private final Map<String, RecordingInProgress> recordingsInProgress = new ConcurrentHashMap<>();

    /**
     * @param recordingsFolder         folder of the CSV files (it is created if it does not exist)
     * @param monitoringSessionManager to read the session, save the file names and mark it as completed or failed
     * @param patientManager           to read the name and surname of the patient for the file name
     * @throws StorageException if the folder cannot be created
     */
    public MonitoringService(Path recordingsFolder, MonitoringSessionManagerJDBC monitoringSessionManager,
                             PatientManagerJDBC patientManager) throws StorageException {
        this.recordingsFolder = Objects.requireNonNull(recordingsFolder, "The recordings folder cannot be null").toAbsolutePath();
        this.monitoringSessionManager = Objects.requireNonNull(monitoringSessionManager);
        this.patientManager = Objects.requireNonNull(patientManager);
        try {
            Files.createDirectories(this.recordingsFolder);
        } catch (IOException e) {
            throw new StorageException("Cannot create the recordings folder: " + this.recordingsFolder, e);
        }
    }

    /**
     * Method that receives a signs and symptoms questionnaire by parameter and calls the appropriate method of
     * SignsAndSymptomsManagerJDBC in order to insert the questionnaire in the database.
     * @param questionnaire SignsAndSymptoms instance.
     * @return the generated ID for the questionnaire once it is inserted in the database.
     */
    public int submitSignsAndSymptoms(SignsAndSymptoms questionnaire){
        // First, we check that all the fields are initialized using the validateNotBlank private method
        // TODO CHECK IF THE QUESTIONNAIRE FIELDS ARE NULL OR NOT??
//        validateNotBlank(questionnaire.getDailyLifeInterferenceLevel(), "Daily life interference level is required");
//        validateNotBlank(questionnaire.getFatigueLevel(), "Fatigue level is required");
//        validateNotBlank(questionnaire.getHasMotorTics().toString(), "Email is required");
//        validateNotBlank(patient.getPhoneNumber(), "Phone number is requires");
//        validateNotBlank(patient.getDateOfBirth().toString(), "Date of birth is required");
//        validateNotBlank(patient.getGender().toString(), "Gender is required");

        try {
            boolean successfulInsertion = signsAndSymptomsManager.insertSignsAndSymptoms(questionnaire);

            if(successfulInsertion){
                return questionnaire.getSignsAndSymptomsID();
            }
            throw new IllegalArgumentException("Error inserting the signs and symptoms questionnaire in the database");

        } catch(StorageException e){
            throw new IllegalStateException("Error inserting the signs and symptoms questionnaire ", e);
        }
    }

    /**
     * Method that receives a monitoring session object by parameter and calls the appropriate method of
     * MonitoringSessionManagerJDBC in order to insert the session in the database.
     * @param monitoringSession MonitoringSession instance.
     * @return the generated ID for the session once it is inserted in the database.
     */
    public int submitMonitoringSession(MonitoringSession monitoringSession){
        // First, we check that all the fields are initialized using the validateNotBlank private method
        // TODO CHECK IF THE MONITORING SESSION FIELDS ARE NULL OR NOT??
//        validateNotBlank(questionnaire.getDailyLifeInterferenceLevel(), "Daily life interference level is required");
//        validateNotBlank(questionnaire.getFatigueLevel(), "Fatigue level is required");
//        validateNotBlank(questionnaire.getHasMotorTics().toString(), "Email is required");
//        validateNotBlank(patient.getPhoneNumber(), "Phone number is requires");
//        validateNotBlank(patient.getDateOfBirth().toString(), "Date of birth is required");
//        validateNotBlank(patient.getGender().toString(), "Gender is required");

        try {
            boolean successfulInsertion = monitoringSessionManager.insertMonitoringSession(monitoringSession);

            if(successfulInsertion){
                return monitoringSession.getMonitoringSessionID();
            }
            throw new IllegalArgumentException("Error inserting the monitoring session in the database");

        } catch(StorageException e){
            throw new IllegalStateException("Error inserting the monitoring session ", e);
        }
    }






    /**
     * Stores one block of a recording.
     *
     * @param patientID patient that is logged in on the connection that sent the block
     * @param block     the block, already checked by ServerProtocol
     * @return the final CSV file if this block was the last one (59), or null if more blocks are expected
     * @throws IllegalArgumentException if the session does not exist or belongs to another patient
     * @throws IllegalStateException    if the session does not accept blocks or the block is not the expected one
     * @throws StorageException         if the file or the database cannot be written
     */
    public Path storeBlock(int patientID, MonitoringBlock block) throws StorageException {
        String key = recordingKey(block.monitoringSessionID(), block.channels());

        RecordingInProgress recording;
        if (block.blockIndex() == 0) {
            recording = startRecording(patientID, block, key);
        } else {
            recording = recordingsInProgress.get(key);
            if (recording == null) {
                throw new IllegalStateException("Block 0 of this recording was not received. Please send the recording again");
            }
            if (recording.patientID != patientID) {
                throw new IllegalArgumentException("This recording belongs to another patient");
            }
        }

        synchronized (recording) {
            if (recording.isClosed()) {
                throw new IllegalStateException("This recording was cancelled. Please send the recording again");
            }
            // A repeated block (for example, the client sent it again after a timeout) is accepted but not written twice
            if (block.blockIndex() == recording.nextBlockIndex - 1 && block.blockIndex() > 0) {
                return null;
            }
            if (block.blockIndex() != recording.nextBlockIndex) {
                throw new IllegalStateException("Block " + recording.nextBlockIndex + " was expected, but block "
                        + block.blockIndex() + " was received");
            }
            try {
                recording.append(block);
            } catch (IOException e) {
                cancelRecording(key);
                throw new StorageException("Cannot write the signal file " + recording.partialFile, e);
            }
            if (block.blockIndex() == TOTAL_BLOCKS - 1) {
                return finishRecording(key, recording);
            }
            return null;
        }
    }

    /**
     * Cancels the unfinished recordings of a monitoring session: the ".part" files are deleted and the session
     * becomes FAILED_MONITORING, so the patient can send it again. It is called when the client disconnects
     * in the middle of a submission.
     *
     * @param monitoringSessionID session whose unfinished recordings are cancelled
     * @return true if there was at least one unfinished recording
     */
    public boolean cancelRecordingsOfSession(int monitoringSessionID) {
        RecordingInProgress cancelled = null;
        String prefix = monitoringSessionID + "-";
        for (String key : recordingsInProgress.keySet()) {
            if (key.startsWith(prefix)) {
                RecordingInProgress recording = cancelRecording(key);
                if (recording != null) {
                    cancelled = recording;
                }
            }
        }
        if (cancelled == null) {
            return false;
        }
        try {
            // We keep the real end time of the monitoring; only the state changes
            monitoringSessionManager.concludeMonitoringSession(monitoringSessionID, cancelled.sessionEndTime,
                    MonitoringState.FAILED_MONITORING);
        } catch (StorageException e) {
            System.err.println("Could not mark monitoring session " + monitoringSessionID + " as failed: " + e.getMessage());
        }
        return true;
    }

    /** @return absolute path of the folder where the CSV files are written */
    public Path getRecordingsFolder() {
        return recordingsFolder;
    }


    /**
     * Reads one signal of a monitoring session from its CSV file, for the doctor application (GET_MONITORING_SIGNAL).
     * The database gives the name of the file (column ecg_file or emg_file). In the file, the "#" description lines
     * are skipped and the CSV header ("sample,time_s,ECG" or "sample,time_s,EMG,ECG") says in which column the
     * signal is, so files with one or with two channels can be read.
     *
     * @param monitoringSessionID ID of the session
     * @param signal              ECG or EMG
     * @return the raw values (0-1023) of the signal, one per sample (60,000 for a complete recording of 10 minutes)
     * @throws IllegalStateException if the server has not received that signal of the session
     * @throws StorageException      if the file is missing or damaged
     */
    public int[] readSignal(int monitoringSessionID, SignalMeasured signal) throws StorageException {
        if (signal != SignalMeasured.ECG && signal != SignalMeasured.EMG) {
            throw new IllegalArgumentException("Only an ECG or an EMG signal can be read");
        }
        String fileName = monitoringSessionManager.getSignalFileName(monitoringSessionID, signal);
        if (fileName == null) {
            throw new IllegalStateException("The " + signal + " signal of this monitoring session has not been received");
        }
        // The name comes from our own database, but we still check that the file is inside the recordings folder
        Path file = recordingsFolder.resolve(fileName).normalize();
        if (!file.startsWith(recordingsFolder.normalize())) {
            throw new StorageException("Invalid signal file name: " + fileName);
        }

        int[] values = new int[TOTAL_FRAMES];
        int count = 0;
        int column = -1; // position of the signal in each row; -1 until the header has been read
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue; // description lines of the file
                }
                String[] cells = line.split(",");
                if (column < 0) {
                    //the first line that is not a comment is the CSV header
                    column = Arrays.asList(cells).indexOf(signal.name());
                    if (column < 0) {
                        throw new StorageException("The file " + fileName + " has no " + signal + " column");
                    }
                    continue;
                }
                if (count == values.length) {
                    throw new StorageException("The file " + fileName + " has more than " + TOTAL_FRAMES + " samples");
                }
                values[count++] = Integer.parseInt(cells[column].trim());
            }
        } catch (NoSuchFileException e) {
            throw new StorageException("The signal file " + fileName + " is not in the recordings folder", e);
        } catch (IOException | NumberFormatException | ArrayIndexOutOfBoundsException e) {
            throw new StorageException("The signal file " + fileName + " could not be read", e);
        }
        return Arrays.copyOf(values, count); // a complete file has exactly TOTAL_FRAMES values
    }
    // Private methods

    /** Checks the session and creates the ".part" file with its description and the CSV header (only for block 0) */
    private synchronized RecordingInProgress startRecording(int patientID, MonitoringBlock block, String key)
            throws StorageException {
        MonitoringSession session = monitoringSessionManager.getMonitoringSessionById(block.getMonitoringSessionID());
        if (session == null) {
            throw new IllegalArgumentException("The monitoring session " + block.getMonitoringSessionID() + " does not exist");
        }
        if (session.getPatientID() != patientID) {
            throw new IllegalArgumentException("This monitoring session belongs to another patient");
        }
        MonitoringState state = session.getMonitoringState();
        if (state != MonitoringState.PENDING_SUBMISSION && state != MonitoringState.FAILED_MONITORING) {
            throw new IllegalStateException("This monitoring session is " + state + " and does not accept signal blocks");
        }
        checkChannelsMatchSignal(block.getChannels(), session.getSignalMeasured());

        Patient patient = patientManager.getPatientByUserId(patientID);
        if (patient == null) {
            throw new IllegalStateException("The patient " + patientID + " was not found");
        }

        // If an older attempt of the same recording was left unfinished, it is discarded and we start again
        RecordingInProgress oldAttempt = recordingsInProgress.remove(key);
        if (oldAttempt != null) {
            oldAttempt.closeAndDelete();
        }

        Path finalFile = recordingsFolder.resolve(buildBaseFileName(patient, session) + "_" + signalLabel(block.channels()) + ".csv");
        Path partialFile = recordingsFolder.resolve(finalFile.getFileName() + PARTIAL_SUFFIX);
        try {
            // newBufferedWriter creates the file, or empties it if it already exists
            BufferedWriter writer = Files.newBufferedWriter(partialFile, StandardCharsets.UTF_8);
            writer.write(fileDescription(patient, session, block.channels()));
            writer.write(csvHeader(block.channels()));
            writer.write('\n');
            RecordingInProgress recording = new RecordingInProgress(session, patientID, block.channels(), partialFile,
                    finalFile, writer);
            recordingsInProgress.put(key, recording);
            return recording;
        } catch (IOException e) {
            throw new StorageException("Cannot create the signal file " + partialFile, e);
        }
    }

    /**
     * Closes the file, renames ".part" to ".csv", saves the file name in the database and updates the session state
     * when all its signals are stored
     */
    private Path finishRecording(String key, RecordingInProgress recording) throws StorageException {
        try {
            recording.writer.close();
            Files.move(recording.partialFile, recording.finalFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            cancelRecording(key);
            throw new StorageException("Cannot save the signal file " + recording.finalFile, e);
        } finally {
            recordingsInProgress.remove(key);
        }

        // The database keeps the name of the file of each signal (column ecg_file or emg_file of the session).
        // A file with both channels ([0, 1]) is saved in both columns.
        String fileName = recording.finalFile.getFileName().toString();
        for (int channel : recording.channels) {
            SignalMeasured signal = (channel == EMG_CHANNEL) ? SignalMeasured.EMG : SignalMeasured.ECG;
            monitoringSessionManager.saveSignalFileName(recording.monitoringSessionID, signal, fileName);
        }

        if (allSignalsStored(recording)) {
            monitoringSessionManager.concludeMonitoringSession(recording.monitoringSessionID, recording.sessionEndTime,
                    MonitoringState.COMPLETED_MONITORING);
        }
        return recording.finalFile;
    }

    /**
     * Removes one recording in progress and deletes its ".part" file
     *
     * @return the cancelled recording, or null if there was no recording with that key
     */
    private RecordingInProgress cancelRecording(String key) {
        RecordingInProgress recording = recordingsInProgress.remove(key);
        if (recording != null) {
            synchronized (recording) {
                recording.closeAndDelete();
            }
        }
        return recording;
    }

    /**
     * ECG and EMG sessions are complete with their one file. A BOTH session needs the two signals: the patient
     * application records the ECG first and the EMG after it, so they arrive as two recordings (two files).
     * The database says which files of the session have already been received.
     */
    private boolean allSignalsStored(RecordingInProgress recording) throws StorageException {
        int sessionID = recording.monitoringSessionID;
        boolean ecgStored = monitoringSessionManager.getSignalFileName(sessionID, SignalMeasured.ECG) != null;
        boolean emgStored = monitoringSessionManager.getSignalFileName(sessionID, SignalMeasured.EMG) != null;
        return switch (recording.signalMeasured) {
            case ECG -> ecgStored;
            case EMG -> emgStored;
            case BOTH -> ecgStored && emgStored;
            case NONE -> false;
        };
    }

    /** The channels of the blocks must agree with the signal saved in SUBMIT_MONITORING_SESSION */
    private static void checkChannelsMatchSignal(int[] channels, SignalMeasured signalMeasured) {
        boolean valid = switch (signalMeasured) {
            case ECG -> Arrays.equals(channels, new int[]{ECG_CHANNEL});
            case EMG -> Arrays.equals(channels, new int[]{EMG_CHANNEL});
            case BOTH -> true; // [0], [1] or [0, 1]: ServerProtocol already accepts only these three
            case NONE -> false;
        };
        if (!valid) {
            throw new IllegalArgumentException("The channels " + Arrays.toString(channels)
                    + " do not match the signal of this session (" + signalMeasured + ")");
        }
    }

    /** Name_Surname_yyyy-MM-dd_HH-mm-ss_session7 (the date and time are the start of the monitoring) */
    private static String buildBaseFileName(Patient patient, MonitoringSession session) {
        LocalDateTime start = session.getStartTime() != null ? session.getStartTime() : LocalDateTime.now();
        return cleanForFileName(patient.getName()) + "_" + cleanForFileName(patient.getSurname()) + "_"
                + start.format(FILE_DATE_TIME) + "_session" + session.getMonitoringSessionID();
    }

    /**
     * The first lines of the file, starting with "#", say whose signal it is and when it was recorded, so the file
     * can be understood without the database. Programs that read CSV files can skip them (for example,
     * pandas.read_csv(file, comment='#') in Python).
     */
    private static String fileDescription(Patient patient, MonitoringSession session, int[] channels) {
        String start = session.getStartTime() != null ? session.getStartTime().format(HEADER_DATE_TIME) : "unknown";
        String end = session.getEndTime() != null ? session.getEndTime().format(HEADER_DATE_TIME) : "unknown";
        StringBuilder channelNames = new StringBuilder();
        for (int channel : channels) {
            if (!channelNames.isEmpty()) {
                channelNames.append(", ");
            }
            channelNames.append(channel == EMG_CHANNEL ? "EMG on BITalino A1" : "ECG on BITalino A2");
        }
        return "# TicTrack physiological signal recording\n"
                + "# Patient: " + patient.getName() + " " + patient.getSurname() + " (patient ID " + patient.getPatientID() + ")\n"
                + "# Monitoring: " + start + " to " + end + " (session " + session.getMonitoringSessionID()
                + ", signals of the session: " + session.getSignalMeasured() + ")\n"
                + "# This file: " + channelNames + ", " + SAMPLING_FREQUENCY + " Hz, raw values 0-1023\n";
    }

    /**
     * Makes a text safe for a file name on Windows, macOS and Linux: accents are removed ("Fandiño" becomes
     * "Fandino") and anything that is not a letter or a digit becomes "-".
     */
    private static String cleanForFileName(String text) {
        String withoutAccents = Normalizer.normalize(text.trim(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        String clean = withoutAccents.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return clean.isEmpty() ? "patient" : clean;
    }

    private static String recordingKey(int monitoringSessionID, int[] channels) {
        return monitoringSessionID + "-" + signalLabel(channels);
    }

    /** [0] = EMG, [1] = ECG, [0, 1] = EMG-ECG */
    private static String signalLabel(int[] channels) {
        StringBuilder label = new StringBuilder();
        for (int channel : channels) {
            if (!label.isEmpty()) {
                label.append('-');
            }
            label.append(channel == EMG_CHANNEL ? "EMG" : "ECG");
        }
        return label.toString();
    }

    /** sample,time_s,ECG (raw BITalino values 0-1023, one row per frame) */
    private static String csvHeader(int[] channels) {
        return "sample,time_s," + signalLabel(channels).replace('-', ',');
    }

    /**
     * One recording that is being received: its open file and the next block we expect.
     * It is only used inside this class.
     */
    private static final class RecordingInProgress {
        private final int monitoringSessionID;
        private final LocalDateTime sessionEndTime;
        private final SignalMeasured signalMeasured;
        private final int patientID;
        private final int[] channels;
        private final Path partialFile;
        private final Path finalFile;
        private final BufferedWriter writer;
        private int nextBlockIndex = 0;
        private boolean closed = false;

        private RecordingInProgress(MonitoringSession session, int patientID, int[] channels, Path partialFile,
                                    Path finalFile, BufferedWriter writer) {
            this.monitoringSessionID = session.getMonitoringSessionID();
            this.sessionEndTime = session.getEndTime();
            this.signalMeasured = session.getSignalMeasured();
            this.patientID = patientID;
            this.channels = channels.clone();
            this.partialFile = partialFile;
            this.finalFile = finalFile;
            this.writer = writer;
        }

        /** Writes the 1000 frames of the block: sample number, time in seconds and one value per channel */
        private void append(MonitoringBlock block) throws IOException {
            int[][] frames = block.getFrames();
            for (int frameIndex = 0; frameIndex < frames.length; frameIndex++) {
                int sampleNumber = block.getBlockIndex() * FRAMES_PER_BLOCK + frameIndex;
                // At 100 Hz, sample 250 is at 2.50 s. Integer maths avoids decimal-comma problems on Spanish computers
                writer.write(sampleNumber + "," + (sampleNumber / SAMPLING_FREQUENCY) + "."
                        + String.format("%02d", sampleNumber % SAMPLING_FREQUENCY));
                for (int value : frames[frameIndex]) {
                    writer.write(',');
                    writer.write(Integer.toString(value));
                }
                writer.write('\n'); // always "\n", so the file is the same on Windows and on Mac
            }
            writer.flush();
            nextBlockIndex++;
        }

        private boolean isClosed() {
            return closed;
        }

        /** Closes the writer quietly and deletes the incomplete ".part" file */
        private void closeAndDelete() {
            closed = true;
            try {
                writer.close();
            } catch (IOException e) {
                // We are discarding the file anyway
            }
            try {
                Files.deleteIfExists(partialFile);
            } catch (IOException e) {
                System.err.println("Could not delete the incomplete file " + partialFile + ": " + e.getMessage());
            }
        }
    }
}
