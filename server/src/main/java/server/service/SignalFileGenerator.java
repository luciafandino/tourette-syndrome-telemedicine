package server.service;

import server.exceptions.StorageException;
import server.model.MonitoringBlock;
import server.model.MonitoringSession;
import server.model.Patient;
import server.model.enums.SignalMeasured;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.time.format.DateTimeFormatter;

import static server.infrastructure.protocol.ServerProtocol.SAMPLING_FREQUENCY;
import static server.infrastructure.protocol.ServerProtocol.FRAMES_PER_BLOCK;
import static server.infrastructure.protocol.ServerProtocol.TOTAL_FRAMES;

/**
 * Class responsible for creating, writing, completing, deleting and reading physiological recording files.
 * Each monitoring session has a single CSV recording, which may contain EMG, ECG or both signals.
 */
public class SignalFileGenerator {
    private static final String CSV_EXTENSION = ".csv";
    private static final String PARTIAL_SUFFIX = ".part";
    // Date and time in the file name: "-" instead of ":" because ":" is not allowed in file names
    private static final DateTimeFormatter FILE_NAME_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private final Path recordingsFolder;

    /**
     * Constructor of SignalFileGenerator. Creates the recordings folder if it does not exist.
     */
    public SignalFileGenerator(Path recordingsFolder) throws StorageException {
        this.recordingsFolder = Objects.requireNonNull(recordingsFolder).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.recordingsFolder);
        } catch (IOException e) {
            throw new StorageException("The recordings folder could not be created", e);
        }
    }

    /**
     * Creates a temporary CSV file containing the recording description and the corresponding CSV header.
     */
    public void createRecording(Patient patient, MonitoringSession monitoringSession) throws StorageException {
        Objects.requireNonNull(patient);
        Objects.requireNonNull(monitoringSession);
        int monitoringSessionID = monitoringSession.getMonitoringSessionID();
        Path partialFile = getPartialRecordingPath(monitoringSessionID);
        try (BufferedWriter writer = Files.newBufferedWriter(partialFile, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            // Write the recording description
            writeRecordingDescription(writer, patient, monitoringSession);
            // Write the CSV header
            writer.write(generateCSVHeader(monitoringSession.getSignalMeasured()));
            writer.newLine();
        } catch (IOException e) {
            throw new StorageException("The temporary recording could not be created", e);
        }
    }

    /**
     * Appends the physiological samples of one monitoring block to its corresponding temporary CSV file.
     */
    public void appendBlock(MonitoringBlock block) throws StorageException {
        Objects.requireNonNull(block);
        int monitoringSessionID = block.getMonitoringSessionID();
        int blockIndex = block.getBlockIndex();
        int[][] frames = block.getFrames();
        Path partialFile = getPartialRecordingPath(monitoringSessionID);
        try (BufferedWriter writer = Files.newBufferedWriter(partialFile, StandardCharsets.UTF_8, StandardOpenOption.APPEND)) {
            for (int i = 0; i < frames.length; i++) {
                // Position of the frame in the full recording
                int sampleNumber = blockIndex * FRAMES_PER_BLOCK + i;
                // Time corresponding to the sample
                double timeInSeconds = (double) sampleNumber / SAMPLING_FREQUENCY;
                // Write sample number and time
                writer.write(Integer.toString(sampleNumber));
                writer.write(",");
                writer.write(Double.toString(timeInSeconds));
                // Write the physiological samples
                for (int j = 0; j < frames[i].length; j++) {
                    writer.write(",");
                    writer.write(Integer.toString(frames[i][j]));
                }
                writer.newLine();
            }
        } catch (IOException e) {
            throw new StorageException("The monitoring block could not be written", e);
        }
    }

    /**
     * Converts a temporary recording into its final CSV file and returns the generated file name.
     * This method must only be called after MonitoringService has confirmed that all blocks have been stored.
     */
    public String completeRecording(Patient patient, MonitoringSession monitoringSession) throws StorageException {
        Objects.requireNonNull(patient);
        Objects.requireNonNull(monitoringSession);
        int monitoringSessionID = monitoringSession.getMonitoringSessionID();

        Path partialFile = getPartialRecordingPath(monitoringSessionID);
        Path finalFile = recordingsFolder.resolve(generateRecordingFileName(patient, monitoringSession));
        try {
            Files.move(partialFile, finalFile);
            return finalFile.getFileName().toString();
        } catch (IOException e) {
            throw new StorageException("The recording could not be completed", e);
        }
    }

    /**
     * Deletes the temporary file associated with an incomplete monitoring submission.
     */
    public void deleteIncompleteRecording(int monitoringSessionID) throws StorageException {
        Path partialFile = getPartialRecordingPath(monitoringSessionID);
        try {
            Files.deleteIfExists(partialFile);
        } catch (IOException e) {
            throw new StorageException("The incomplete recording could not be deleted", e);
        }
    }

    /**
     * Reads the requested physiological signal from a completed CSV recording.
     * @return the raw physiological samples of the signal
     */
    public int[] readSignal(String recordingFileName, SignalMeasured signal) throws StorageException {
        Objects.requireNonNull(recordingFileName);
        Objects.requireNonNull(signal);
        if (signal != SignalMeasured.EMG && signal != SignalMeasured.ECG) {
            throw new IllegalArgumentException("Only EMG or ECG can be requested");
        }
        Path recordingFile = resolveRecordingPath(recordingFileName);
        int[] values = new int[TOTAL_FRAMES];
        int sampleCounter = 0;
        try (BufferedReader reader = Files.newBufferedReader(recordingFile, StandardCharsets.UTF_8)) {
            // Read the CSV header
            String header = readCSVHeader(reader);
            // Find the column of the requested signal
            int signalColumn = findSignalColumn(header, signal);
            String line;
            // Read each physiological sample
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (sampleCounter >= TOTAL_FRAMES) {
                    throw new StorageException("The recording contains too many samples");
                }
                String[] columns = line.split(",", -1);
                if (signalColumn >= columns.length) {
                    throw new StorageException("Invalid recording row");
                }
                int value = Integer.parseInt(columns[signalColumn].trim());
                if (value < 0 || value > 1023) {
                    throw new StorageException("Invalid physiological sample");
                }
                values[sampleCounter] = value;
                sampleCounter++;
            }
        } catch (IOException | NumberFormatException e) {
            throw new StorageException("The physiological signal could not be read", e);
        }
        // Verify that the recording is complete
        if (sampleCounter != TOTAL_FRAMES) {
            throw new StorageException("The recording contains an incorrect number of samples");
        }
        return values;
    }

    /**
     * Returns the directory containing the recordings.
     */
    public Path getRecordingsFolder() {
        return recordingsFolder;
    }

    // Private methods

    /**
     * Generates the name of the final recording file.
     */
    private String generateRecordingFileName(Patient patient, MonitoringSession monitoringSession) {
        if (monitoringSession.getMonitoringSessionID() == null || monitoringSession.getMonitoringSessionID() <= 0) {
            throw new IllegalArgumentException("Invalid monitoring session ID");
        }
        if (monitoringSession.getStartTime() == null) {
            throw new IllegalArgumentException("The monitoring session has no start time");
        }
        String surname = patient.getSurname();
        String name = patient.getName();

        String dateAndTime = monitoringSession.getStartTime().format(FILE_NAME_DATE_TIME);
        String signal = monitoringSession.getSignalMeasured().name(); // ECG, EMG or BOTH
        return surname + "_" + name + "_" + dateAndTime + "_" + signal + "_session" + monitoringSession.getMonitoringSessionID()
                + CSV_EXTENSION;
    }

    /**
     * Returns the path of the temporary recording.
     */
    private Path getPartialRecordingPath(int monitoringSessionID) {
        String fileName = "session_" + monitoringSessionID + CSV_EXTENSION + PARTIAL_SUFFIX;
        return recordingsFolder.resolve(fileName);
    }

    /**
     * Resolves a recording file name and verifies that it refers to a CSV file inside the recordings folder.
     */
    private Path resolveRecordingPath(String recordingFileName) throws StorageException {
        if (recordingFileName.isBlank() || !recordingFileName.endsWith(CSV_EXTENSION)) {
            throw new StorageException("Invalid recording file name");
        }
        Path recordingFile = recordingsFolder.resolve(recordingFileName).normalize();
        if (!recordingsFolder.equals(recordingFile.getParent())) {
            throw new StorageException("Invalid recording file location");
        }
        return recordingFile;
    }

    /**
     * Writes descriptive information about the recording. Description lines begin with '#' to distinguish them
     * from the physiological samples.
     */
    private void writeRecordingDescription(BufferedWriter writer, Patient patient, MonitoringSession monitoringSession) throws IOException {
        writer.write("# TicTrack physiological signal recording");
        writer.newLine();
        writer.write("# Patient ID: " + patient.getPatientID());
        writer.newLine();
        writer.write("# Monitoring session ID: " + monitoringSession.getMonitoringSessionID());
        writer.newLine();
        writer.write("# Start time: " + monitoringSession.getStartTime());
        writer.newLine();
        writer.write("# End time: " + monitoringSession.getEndTime());
        writer.newLine();
        writer.write("# Signal measured: " + monitoringSession.getSignalMeasured());
        writer.newLine();
        writer.write("# Sampling frequency: " + SAMPLING_FREQUENCY + " Hz");
        writer.newLine();
        writer.write("# Raw physiological samples: 0-1023");
        writer.newLine();
    }

    /**
     * Generates the CSV header according to the physiological signals acquired.
     */
    private String generateCSVHeader(SignalMeasured signalMeasured) {
        Objects.requireNonNull(signalMeasured);
        switch (signalMeasured) {
            case EMG:
                return "sample,time_s,EMG";
            case ECG:
                return "sample,time_s,ECG";
            case BOTH:
                return "sample,time_s,EMG,ECG";
            default:
                throw new IllegalArgumentException("Invalid signal measured");
        }
    }

    /**
     * Skips the recording description and returns the first non-comment line, which is the CSV header.
     */
    private String readCSVHeader(BufferedReader reader) throws IOException, StorageException {
        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.startsWith("#") && !line.isBlank()) {
                return line;
            }
        }
        throw new StorageException("The recording does not contain a CSV header");
    }

    /**
     * Finds the column corresponding to the requested signal.
     */
    private int findSignalColumn(String header, SignalMeasured signal) throws StorageException {
        String[] columns = header.split(",");
        for (int i = 2; i < columns.length; i++) {
            if (columns[i].trim().equals(signal.name())) {
                return i;
            }
        }
        throw new StorageException("The recording does not contain the requested signal");
    }
}