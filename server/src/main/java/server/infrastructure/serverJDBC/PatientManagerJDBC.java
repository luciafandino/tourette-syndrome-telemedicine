package server.infrastructure.serverJDBC;



import server.exceptions.InvalidInputException;
import server.exceptions.StorageException;
import server.model.MonitoringSession;
import server.model.Patient;
import server.model.enums.Gender;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class PatientManagerJDBC {

    private ConnectionManagerJDBC connection;

    public PatientManagerJDBC(ConnectionManagerJDBC connection) {
        this.connection = connection;
    }

    /**
     * Method that inserts a patient in the database.
     * @param patient Patient objected to be inserted into de DB.
     * @throws StorageException if there was any problem.
     */
    public boolean insertPatient(Patient patient) throws StorageException {
        // Guard clauses
        Objects.requireNonNull(patient, "The patient cannot be null");

        // Insert the information
        String sql = "INSERT INTO patients (user_id, name, surname, gender, email, phone, date_of_birth) VALUES (?, ?, ?, ?, ?, ?, ?)";

        // We create the monitoring session record (row) and retrieve from the database the automatically-generated id
        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {

            pstmt.setInt(1, patient.getPatientID());
            pstmt.setString(2, patient.getName());
            pstmt.setString(3, patient.getSurname());
            pstmt.setString(4, patient.getGender().name());
            pstmt.setString(5, patient.getEmail());
            pstmt.setString(6, patient.getPhoneNumber());
            pstmt.setString(7, patient.getDateOfBirth() != null ? patient.getDateOfBirth().toString() : null);

            // We execute the INSERT operation making use of the method "executeUpdate" and obtain the amount of rows that were changed when executing the query
            int affectedRows = pstmt.executeUpdate();
            // TODO SHOULD WE SEND BACK THE CREATED OBJECT WITH THE ASSIGNED IDs? / call the setter for the ID?

            // If  rows were affected, then it means that the operation was successful and we return true
            if(affectedRows > 0) {
                return true;
            }

            throw  new StorageException("The patient was not inserted", new SQLException("Missing generated key"));

        } catch (SQLException e) {
            throw new StorageException("Error inserting patient.", e);
        }
    }

    /**
     * Retrieves a patient from the database by their user ID.
     */
    public Patient getPatientByUserId(int userID) throws StorageException {
        String sql = "SELECT * FROM patients WHERE user_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, userID);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return mapResultSetToPatient(rs);
                }
            } catch (InvalidInputException e) {
                throw new RuntimeException(e);
            }
        } catch (SQLException e) {
            throw new StorageException("Error fetching patient with user ID: " + userID, e);
        }
        return null;
    }

    /**
     * Retrieves all patients from the database.
     */
    public List<Patient> getListOfPatients() throws StorageException {
        List<Patient> patients = new ArrayList<>();
        String sql = "SELECT * FROM patients";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {

            while (rs.next()) {
                try {
                    patients.add(mapResultSetToPatient(rs));
                } catch (InvalidInputException e) {
                    throw new RuntimeException(e);
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error retrieving list of patients", e);
        }
        return patients;
    }

    /**
     * Retrieves the patients that chose a doctor (assigned_doctor_id), ordered by surname and name.
     * The doctor application only shows these patients.
     * @param doctorID ID of the doctor (the same as its user ID).
     * @return the patients of the doctor (an empty list if nobody chose this doctor yet).
     * @throws StorageException if the query fails.
     */
    public List<Patient> getPatientsByDoctorId(int doctorID) throws StorageException {
        List<Patient> patients = new ArrayList<>();
        String sql = "SELECT * FROM patients WHERE assigned_doctor_id = ? ORDER BY surname, name";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, doctorID);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    patients.add(mapResultSetToPatient(rs));
                }
            } catch (InvalidInputException e) {
                throw new StorageException("A patient of doctor " + doctorID + " has invalid data in the database", e);
            }
        } catch (SQLException e) {
            throw new StorageException("Error retrieving the patients of doctor ID: " + doctorID, e);
        }
        return patients;
    }

    /**
     * Updates a patient's phone number.
     */
    public boolean updatePatientsData(Patient patient) throws StorageException {
        if (patient == null || patient.getPatientID() <= 0) {
            throw new IllegalArgumentException("Valid patient with userID is required");
        }

        String sql = "UPDATE patients SET name = ?, surname = ?, date_of_birth = ?, email = ?, phone = ? WHERE user_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, patient.getName());
            pstmt.setString(2, patient.getSurname());
            // Stored as text "yyyy-MM-dd", the same format used by insertPatient and read by mapResultSetToPatient
            pstmt.setString(3, patient.getDateOfBirth() != null ? patient.getDateOfBirth().toString() : null);
            pstmt.setString(4, patient.getEmail());

            pstmt.setString(5, patient.getPhoneNumber());
            pstmt.setInt(6, patient.getPatientID());

            int affectedRows = pstmt.executeUpdate();
            return affectedRows > 0;

        } catch (SQLException e) {
            throw new StorageException("Error updating phone for patient ID: " + patient.getPatientID(), e);
        }
    }

    /**
     * Assigns a doctor to a patient.
     */
    public boolean assignDoctor(int patientUserID, int doctorUserID) throws StorageException {
        String sql = "UPDATE patients SET assigned_doctor_id = ? WHERE user_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, doctorUserID);
            pstmt.setInt(2, patientUserID);

            int affectedRows = pstmt.executeUpdate();
            return affectedRows > 0;

        } catch (SQLException e) {
            throw new StorageException("Error assigning doctor to patient ID: " + patientUserID, e);
        }
    }

    /**
     * Deletes a patient profile by their user ID.
     */
    public boolean deletePatientByUserId(int userID) throws StorageException {
        String sql = "DELETE FROM patients WHERE user_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, userID);
            int affectedRows = pstmt.executeUpdate();
            return affectedRows > 0;

        } catch (SQLException e) {
            throw new StorageException("Error deleting patient with user ID: " + userID, e);
        }
    }


    /**
     * Updates the doctor of a patient.
     * @param doctorID the doctor's id.
     * @return true if the doctor was properly assigned to the patient.
     * @throws StorageException if the database fails updating the field.
     */
    public boolean updateAssignedDoctor(int patientID, int doctorID) throws StorageException {
        String sql = "UPDATE patients SET assigned_doctor_id = ? WHERE user_id = ?";
        try (Connection conn = connection.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {

            statement.setInt(1, doctorID);
            statement.setInt(2, patientID);

            return statement.executeUpdate() == 1;

        } catch (SQLException e) {
            throw new StorageException("Error assigning doctor " + doctorID + " to patient " + patientID, e);
        }
    }


    /**
     * Helper method to map a ResultSet row to a Patient POJO.
     */
    private Patient mapResultSetToPatient(ResultSet rs) throws SQLException, InvalidInputException {
        int id = rs.getInt("user_id");
        String name = rs.getString("name");
        String surname = rs.getString("surname");
        String email = rs.getString("email");

        String dobString = rs.getString("date_of_birth");
        LocalDate dob = (dobString != null && !dobString.isEmpty()) ? LocalDate.parse(dobString) : null;

        String phone = rs.getString("phone");
        Gender gender = Gender.valueOf(rs.getString("gender"));
        int doctor_id = rs.getInt("assigned_doctor_id");
        if (rs.wasNull()) {
            doctor_id = -1; // SQL NULL = no doctor chosen yet; the patient app expects -1 for that, never 0
        }
        MonitoringSessionManagerJDBC msmJDBC = new MonitoringSessionManagerJDBC(connection);

        List<MonitoringSession> sessionsOfPatient = new ArrayList<>();
        try {
            sessionsOfPatient = msmJDBC.getMonitoringSessionsByPatientId(id);
        } catch (StorageException e) {
            throw new RuntimeException(e);
        }

        Patient patient = new Patient(id, doctor_id, name, surname, email, dob, phone, gender, sessionsOfPatient);


        return patient;
    }
}