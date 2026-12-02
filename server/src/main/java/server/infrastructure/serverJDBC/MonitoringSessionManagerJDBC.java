package server.infrastructure.serverJDBC;

import server.exceptions.StorageException;
import server.model.MonitoringSession;
import server.model.enums.MonitoringState;
import server.model.enums.SignalMeasured;

import java.sql.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class MonitoringSessionManagerJDBC {
    private final ConnectionManagerJDBC connection;

    public MonitoringSessionManagerJDBC(ConnectionManagerJDBC connection) {
        this.connection = connection;
    }

    /**
     * Inserts a new monitoring session into the database.
     * @param monitoringSession MonitoringSession object to be inserted to the DB.
     * @throws StorageException if there was any problem.
     */
    public boolean insertMonitoringSession(MonitoringSession monitoringSession) throws StorageException {
        // Guard clauses
        Objects.requireNonNull(monitoringSession, "The monitoring session cannot be null");
        if(monitoringSession.getMonitoringSessionID() != null){
            throw new IllegalArgumentException("The monitoring session already has an ID");
        }

        // Insert the information that we have until now
        String sql = "INSERT INTO monitoring_sessions (patient_id, signs_and_symptoms_id, start_time, end_time, state, signal_measured) VALUES (?, ?, ?, ?, ?, ?)";
        // TODO SHOULD WE INSERT ALSO THE ENDTIME--> if yes, add: pstmt.setString(4, monitoringSession.getEndTime() != null ? monitoringSession.getEndTime().toString() : LocalDateTime.now().toString());
        // and lower the numbers of the next lines from 4 to 5 and 6 to 5 --> of the MonitoringState and SignalMeasures attributes.

        // We create the monitoring session record (row) and retrieve from the database the automatically-generated id
        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {

            pstmt.setInt(1, monitoringSession.getPatientID());
            pstmt.setObject(2, monitoringSession.getSignsAndSymptomsID());
            pstmt.setString(3, monitoringSession.getStartTime() != null ? monitoringSession.getStartTime().toString() : LocalDateTime.now().toString());
            // The patient app records first and submits afterwards, so the end time is already known here
            pstmt.setString(4, monitoringSession.getEndTime() != null ? monitoringSession.getEndTime().toString() : null);
            pstmt.setString(5, monitoringSession.getMonitoringState() != null ? monitoringSession.getMonitoringState().name() : null);
            pstmt.setString(6, monitoringSession.getSignalMeasured() != null ? monitoringSession.getSignalMeasured().name() : null);

            // We execute the INSERT operation making use of the method "executeUpdate" and obtain the amount of rows that were changed when executing the query
            int affectedRows = pstmt.executeUpdate();
            // TODO SHOULD WE SEND BACK THE CREATED OBJECT WITH THE ASSIGNED IDs? / call the setter for the ID?

            // If no rows were affected, then it means that the operation failed and we return false
            if(affectedRows == 0) {
                return false;
            }

            // Now, we get the generated primary key of the monitoring session (the monitoring session id, which is assigned by the database), making use of the method "getGeneratedKeys"
            try(ResultSet generatedKeys = pstmt.getGeneratedKeys()){
                if(generatedKeys.next()){
                    int generatedID = generatedKeys.getInt(1);
                    monitoringSession.setMonitoringSessionID(generatedID); // TODO IS THIS CHEATING --> SHOULD WE SEND A RESPONSE PROTOCOL ANSWER??
                    return true;
                }
            }

            throw  new StorageException("The monitoring session was inserted but no ID was returned", new SQLException("Missing generated key"));

        } catch (SQLException e) {
            throw new StorageException("Error inserting monitoring session for patient ID: " + monitoringSession.getPatientID(), e);
        }
    }

    // TODO: CHECK IF WE SHOULD HAVE insertCancelledMonitoringSession AND/OR insertFailedMonitoringSession to handle these scenarios
    // what about get methods for these scenarios?

    /**
     * Retrieves a specific monitoring session using its unique primary key.
     */
    public MonitoringSession getMonitoringSessionById(int monitoringSessionID) throws StorageException {
        String sql = "SELECT * FROM monitoring_sessions WHERE monitoring_session_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, monitoringSessionID);

            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return mapResultSetToMonitoringSession(rs);
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error fetching monitoring session ID: " + monitoringSessionID, e);
        }
        return null;
    }

    /**
     * Retrieves all monitoring sessions associated with a specific patient.
     */
    public List<MonitoringSession> getMonitoringSessionsByPatientId(int patientID) throws StorageException {
        List<MonitoringSession> sessions = new ArrayList<>();
        String sql = "SELECT * FROM monitoring_sessions WHERE patient_id = ? ORDER BY monitoring_session_id DESC";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, patientID);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    sessions.add(mapResultSetToMonitoringSession(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error retrieving sessions for patient ID: " + patientID, e);
        }
        return sessions;
    }

    /**
     * Updates the ending time and state of a monitoring session.
     */
    // TODO CHECK IF WE NEED TO DELETE THIS METHOD
    public boolean concludeMonitoringSession(int monitoringSessionID, LocalDateTime endTime, MonitoringState newState) throws StorageException {
        String sql = "UPDATE monitoring_sessions SET end_time = ?, state = ? WHERE monitoring_session_id  = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, endTime != null ? endTime.toString() : LocalDateTime.now().toString());
            pstmt.setString(2, newState != null ? newState.name() : null);
            pstmt.setInt(3, monitoringSessionID);

            int affectedRows = pstmt.executeUpdate();
            return affectedRows > 0;

        } catch (SQLException e) {
            throw new StorageException("Error concluding monitoring session ID: " + monitoringSessionID, e);
        }
    }

    /**
     * Saves in the monitoring session the name of the CSV file where the server stored one of its signals.
     * Only the file name is saved (not the full path): the file is always in the recordings folder of the server,
     * so the database and that folder can be moved together to another computer.
     * @param monitoringSessionID ID of the monitoring session.
     * @param signal ECG or EMG: it decides the column (ecg_file or emg_file).
     * @param fileName name of the CSV file, for example Ana_Garcia_2026-11-29_10-15-30_session7_ECG.csv.
     * @throws StorageException if the session does not exist or the update fails.
     */
    public void saveSignalFileName(int monitoringSessionID, SignalMeasured signal, String fileName) throws StorageException {
        Objects.requireNonNull(fileName, "The file name cannot be null");
        // The column name comes from this switch, never from the client, so it is safe to put it in the SQL text
        String column = switch (signal) {
            case ECG -> "ecg_file";
            case EMG -> "emg_file";
            default -> throw new IllegalArgumentException("Only an ECG or an EMG file can be saved, not " + signal);
        };
        String sql = "UPDATE monitoring_sessions SET " + column + " = ? WHERE monitoring_session_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, fileName);
            pstmt.setInt(2, monitoringSessionID);

            if (pstmt.executeUpdate() == 0) {
                throw new StorageException("Monitoring session " + monitoringSessionID + " does not exist");
            }
        } catch (SQLException e) {
            throw new StorageException("Error saving the signal file of monitoring session ID: " + monitoringSessionID, e);
        }
    }

    /**
     * Returns the name of the CSV file with one signal of a monitoring session (the doctor application will use it
     * to show the signal).
     * @param monitoringSessionID ID of the monitoring session.
     * @param signal ECG or EMG.
     * @return the file name, or null if the server has not received that signal (or the session does not exist).
     * @throws StorageException if the query fails.
     */
    public String getSignalFileName(int monitoringSessionID, SignalMeasured signal) throws StorageException {
        String column = switch (signal) {
            case ECG -> "ecg_file";
            case EMG -> "emg_file";
            default -> throw new IllegalArgumentException("Only ECG or EMG files exist, not " + signal);
        };
        String sql = "SELECT " + column + " FROM monitoring_sessions WHERE monitoring_session_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, monitoringSessionID);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new StorageException("Error reading the signal file of monitoring session ID: " + monitoringSessionID, e);
        }
    }

    /**
     * Saves the comment of the doctor about a monitoring session, with the date and time when it was written.
     * Writing a new comment replaces the old one (the doctor can correct it).
     * @param monitoringSessionID ID of the monitoring session.
     * @param feedback text written by the doctor (already checked by ServerProtocol).
     * @param feedbackTime date and time of the comment.
     * @throws StorageException if the session does not exist or the update fails.
     */
    public void saveDoctorFeedback(int monitoringSessionID, String feedback, LocalDateTime feedbackTime) throws StorageException {
        Objects.requireNonNull(feedback, "The feedback cannot be null");
        Objects.requireNonNull(feedbackTime, "The feedback time cannot be null");
        String sql = "UPDATE monitoring_sessions SET doctor_feedback = ?, feedback_time = ? WHERE monitoring_session_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, feedback);
            pstmt.setString(2, feedbackTime.withNano(0).toString()); // the same text format as the other dates
            pstmt.setInt(3, monitoringSessionID);

            if (pstmt.executeUpdate() == 0) {
                throw new StorageException("Monitoring session " + monitoringSessionID + " does not exist");
            }
        } catch (SQLException e) {
            throw new StorageException("Error saving the feedback of monitoring session ID: " + monitoringSessionID, e);
        }
    }

    /**
     * Deletes a specific monitoring session using its unique primary key.
     */
    public boolean deleteMonitoringSession(int monitoringSessionID) throws StorageException {
        String sql = "DELETE FROM monitoring_sessions WHERE monitoring_session_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, monitoringSessionID);

            int affectedRows = pstmt.executeUpdate();
            return affectedRows > 0;

        } catch (SQLException e) {
            throw new StorageException("Error deleting monitoring session ID: " + monitoringSessionID, e);
        }
    }

    /**
     * Helper method to map a ResultSet row (a database row) into a MonitoringSession POJO, handling enums and dates.
     */
    private MonitoringSession mapResultSetToMonitoringSession(ResultSet rs) throws SQLException {
        int monitoringSessionID = rs.getInt("monitoring_session_id");
        int patientID = rs.getInt("patient_id");
        int signsAndSymptomsID = rs.getInt("signs_and_symptoms_id");

        String startTimeString = rs.getString("start_time");
        LocalDateTime startTime = (startTimeString != null && !startTimeString.isEmpty()) ? LocalDateTime.parse(startTimeString) : null;

        String endTimeString = rs.getString("end_time");
        LocalDateTime endTime = (endTimeString != null && !endTimeString.isEmpty()) ? LocalDateTime.parse(endTimeString) : null;

        MonitoringState monitoringState = MonitoringState.valueOf(rs.getString("state"));

        SignalMeasured signalMeasured = SignalMeasured.valueOf(rs.getString("signal_measured"));

        MonitoringSession session = new MonitoringSession(monitoringSessionID, patientID, signsAndSymptomsID, startTime,
                endTime, monitoringState, signalMeasured);

        // Information for the doctor: which signal files exist and the comment of the doctor
        session.setSignalsReceived(rs.getString("ecg_file") != null, rs.getString("emg_file") != null);
        String feedbackTimeString = rs.getString("feedback_time");
        LocalDateTime feedbackTime = (feedbackTimeString != null && !feedbackTimeString.isEmpty()) ? LocalDateTime.parse(feedbackTimeString) : null;
        session.setDoctorFeedback(rs.getString("doctor_feedback"), feedbackTime);
        return session;
    }
}