package server.infrastructure.serverJDBC;

import server.exceptions.StorageException;
import server.model.SignsAndSymptoms;
import server.model.enums.MonitoringState;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.time.LocalDateTime;

public class SignsAndSymptomsManagerJDBC {
    private final ConnectionManagerJDBC connection;

    public SignsAndSymptomsManagerJDBC(ConnectionManagerJDBC connection) {
        this.connection = connection;
    }

    /**
     * Inserts a new "signs and symptoms" questionnaire into the database.
     * @param signsAndSymptoms SignsAndSymptoms object to be inserted into the DB.
     * @throws StorageException if there was any problem.
     */
    public boolean insertSignsAndSymptoms(SignsAndSymptoms signsAndSymptoms) throws StorageException {
        // Guard clauses
        Objects.requireNonNull(signsAndSymptoms, "The signs and symptoms questionnaire cannot be null");
        if(signsAndSymptoms.getSignsAndSymptomsID() != null){
            throw new IllegalArgumentException("The signs and symptoms questionnaire already has an ID");
        }

        // Insert the information that we have until now
        String sql = "INSERT INTO signs_and_symptoms (patient_id, has_motor_tics, has_vocal_tics, tic_severity_level, " +
                "has_muscle_tension, has_premonitory_urge, stress_level, fatigue_level, daily_life_interference_level, reported_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";


        // We create the monitoring session record (row) and retrieve from the database the automatically-generated id
        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {

            pstmt.setInt(1, signsAndSymptoms.getPatientID());
            pstmt.setBoolean(2, signsAndSymptoms.getHasMotorTics());
            pstmt.setBoolean(3, signsAndSymptoms.getHasVocalTics());
            pstmt.setInt(4, signsAndSymptoms.getTicSeverityLevel());
            pstmt.setBoolean(5, signsAndSymptoms.getHasMuscleTension());
            pstmt.setBoolean(6, signsAndSymptoms.getHasPremonitoryUrge());
            pstmt.setInt(7, signsAndSymptoms.getStressLevel());
            pstmt.setInt(8, signsAndSymptoms.getFatigueLevel());
            // to store the signs and symptoms "together with the date": the server clock sets it
            pstmt.setString(10, LocalDateTime.now().withNano(0).toString());
            pstmt.setInt(9, signsAndSymptoms.getDailyLifeInterferenceLevel());

            // We execute the INSERT operation making use of the method "executeUpdate" and obtain the amount of rows that were changed when executing the query
            int affectedRows = pstmt.executeUpdate();
            // TODO SHOULD WE SEND BACK THE CREATED OBJECT WITH THE ASSIGNED IDs? / call the setter for the ID?

            // If no rows were affected, then it means that the operation failed and we return false
            if(affectedRows == 0) {
                return false;
            }

            // Now, we get the generated primary key of the signs and symptoms questionnaire (the signs and symptoms id, which is assigned by the database), making use of the method "getGeneratedKeys"
            try(ResultSet generatedKeys = pstmt.getGeneratedKeys()){
                if(generatedKeys.next()){
                    int generatedID = generatedKeys.getInt(1);
                    signsAndSymptoms.setSignsAndSymptomsID(generatedID); // TODO IS THIS CHEATING --> SHOULD WE SEND A RESPONSE PROTOCOL ANSWER??
                    return true;
                }
            }
            throw  new StorageException("The \"signs and symptoms\" questionnaire was inserted but no ID was returned", new SQLException("Missing generated key"));

        } catch (SQLException e) {
            throw new StorageException("Error inserting \"signs and symptoms\" questionnaire for patient ID: " + signsAndSymptoms.getPatientID(), e);
        }
    }

    /**
     * Retrieves a specific "signs and symptoms" questionnaire using its primary key.
     */
    public SignsAndSymptoms getSignsAndSymptomsByID(int signsAndSymptomsID) throws StorageException {
        String sql = "SELECT * FROM signs_and_symptoms WHERE symptom_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, signsAndSymptomsID);

            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return mapResultSetToSignsAndSymptoms(rs);
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error fetching \"signs and symptoms\" questionnaire with ID: " + signsAndSymptomsID, e);
        }
        return null;
    }

    /**
     * Retrieves the "signs and symptoms" questionnaires of a patient whose monitoring session has been COMPLETED
     * (the newest first). A questionnaire whose recording failed or was never sent is not returned.
     * NOTE: the JOIN links each questionnaire with its monitoring session (monitoring_sessions.signs_and_symptoms_id).
     * @param patientID ID of the patient.
     * @return list of questionnaires of completed monitoring sessions (empty if there are none).
     * @throws StorageException if the query fails.
     */
    public List<SignsAndSymptoms> getCompletedQuestionnairesByPatientId(int patientID) throws StorageException {
        List<SignsAndSymptoms> questionnaires = new ArrayList<>();
        String sql = "SELECT signs_and_symptoms.* FROM signs_and_symptoms "
                + "JOIN monitoring_sessions ON monitoring_sessions.signs_and_symptoms_id = signs_and_symptoms.symptom_id "
                + "WHERE signs_and_symptoms.patient_id = ? AND monitoring_sessions.state = ? "
                + "ORDER BY signs_and_symptoms.symptom_id DESC";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, patientID);
            pstmt.setString(2, MonitoringState.COMPLETED_MONITORING.name());
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    questionnaires.add(mapResultSetToSignsAndSymptoms(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error retrieving the completed questionnaires of patient ID: " + patientID, e);
        }
        return questionnaires;
    }

    /**
     * Retrieves all "signs and symptoms" questionnaire associated with a specific patient.
     */
    public List<SignsAndSymptoms> getSignsAndSymptomsByPatientID(int patientID) throws StorageException {
        List<SignsAndSymptoms> sessions = new ArrayList<>();
        String sql = "SELECT * FROM signs_and_symptoms WHERE patient_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, patientID);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    sessions.add(mapResultSetToSignsAndSymptoms(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error retrieving \"signs and symptoms\" questionnaire for patient ID: " + patientID, e);
        }
        return sessions;
    }


    /**
     * Deletes a specific "signs and symptoms" questionnaire using its primary key.
     */
    public boolean deleteSignsAndSymptoms(int signsAndSymptomsID) throws StorageException {
        String sql = "DELETE FROM signs_and_symptoms WHERE symptom_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, signsAndSymptomsID);

            int affectedRows = pstmt.executeUpdate();
            return affectedRows > 0;

        } catch (SQLException e) {
            throw new StorageException("Error deleting \"signs and symptoms\" questionnaire with ID: " + signsAndSymptomsID, e);
        }
    }

    /**
     * Helper method to map a ResultSet row into a SignsAndSymptoms POJO.
     */
    private SignsAndSymptoms mapResultSetToSignsAndSymptoms(ResultSet rs) throws SQLException {
        int signsAndSymptomsID = rs.getInt("symptom_id");
        int patientID = rs.getInt("patient_id");
        boolean hasMotorTics = rs.getInt("has_motor_tics") == 1;
        boolean hasVocalTics = rs.getInt("has_vocal_tics") == 1;
        int ticSeverityLevel = rs.getInt("tic_severity_level");
        boolean hasMuscleTension = rs.getInt("has_muscle_tension") == 1;
        boolean hasPremonitoryUrge = rs.getInt("has_premonitory_urge") == 1;
        int stressLevel = rs.getInt("stress_level");
        int fatigueLevel = rs.getInt("fatigue_level");
        int dailyLifeInterferenceLevel = rs.getInt("daily_life_interference_level");

        SignsAndSymptoms signsAndSymptoms = new SignsAndSymptoms(signsAndSymptomsID, patientID, hasMotorTics, hasVocalTics,
                ticSeverityLevel, hasMuscleTension, hasPremonitoryUrge, stressLevel, fatigueLevel, dailyLifeInterferenceLevel);

        // Date and time when the server received the questionnaire (the doctor sees it next to the answers)
        String reportedAtString = rs.getString("reported_at");
        signsAndSymptoms.setReportedAt((reportedAtString != null && !reportedAtString.isEmpty()) ? LocalDateTime.parse(reportedAtString) : null);
        return signsAndSymptoms;
    }
}