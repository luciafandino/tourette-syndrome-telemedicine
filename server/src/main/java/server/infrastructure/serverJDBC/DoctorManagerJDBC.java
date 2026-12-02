package server.infrastructure.serverJDBC;

import server.exceptions.StorageException;
import server.model.Doctor;
import server.model.enums.AccountStatus;
import server.model.enums.DoctorSpecialty;
import server.model.enums.Gender;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.ArrayList;
import java.util.Objects;


public class DoctorManagerJDBC {
    private ConnectionManagerJDBC connection;

    public DoctorManagerJDBC(ConnectionManagerJDBC connection) {
        this.connection = connection;
    }

    /**
     * Inserts a new doctor profile into the database.
     * Note: The user_id must already exist in the 'users' table due to the foreign key.
     * @param doctor Patient object to be inserted in the DB.
     * @throws StorageException if there is a problem when inserting the doctor in the DB.
     */
    public boolean insertDoctor(Doctor doctor) throws StorageException {
        // Guard clauses
        Objects.requireNonNull(doctor, "The doctor cannot be null");

        // Insert the information
        String sql = "INSERT INTO doctors (user_id, name, surname, email, specialty, gender, account_status) VALUES (?, ?, ?, ?, ?, ?, ?)";

        // We create the monitoring session record (row) and retrieve from the database the automatically-generated id
        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {

            pstmt.setInt(1, doctor.getDoctorID());
            pstmt.setString(2, doctor.getName());
            pstmt.setString(3, doctor.getSurname());
            pstmt.setString(4, doctor.getEmail());
            pstmt.setString(5, doctor.getDoctorSpecialty().name());
            pstmt.setString(6, doctor.getGender().name());
            pstmt.setString(7, doctor.getStatus().name());

            // We execute the INSERT operation making use of the method "executeUpdate" and obtain the amount of rows that were changed when executing the query
            int affectedRows = pstmt.executeUpdate();
            // TODO SHOULD WE SEND BACK THE CREATED OBJECT WITH THE ASSIGNED IDs? / call the setter for the ID?

            // If  rows were affected, then it means that the operation was successful and we return true
            if(affectedRows > 0) {
                return true;
            }

            throw  new StorageException("The doctor was not inserted", new SQLException("Missing generated key"));

        } catch (SQLException e) {
            throw new StorageException("Error inserting doctor.", e);
        }
    }

    /**
     * Retrieves a doctor profile by their user ID.
     */
    public Doctor getDoctorByUserId(int userID) throws StorageException {
        String sql = "SELECT * FROM doctors WHERE user_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, userID);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    int id = rs.getInt("user_id"); // the doctors table has no "id" column, its key is user_id
                    String name = rs.getString("name");
                    String surname = rs.getString("surname");
                    String email = rs.getString("email");
                    DoctorSpecialty specialty = DoctorSpecialty.valueOf(rs.getString("specialty"));
                    Gender gender = Gender.valueOf(rs.getString("gender"));
                    AccountStatus accountStatus = AccountStatus.valueOf(rs.getString("account_status"));

                    return new Doctor(id, name, surname, email, specialty, gender, accountStatus);
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error fetching doctor with user ID: " + userID, e);
        }
        return null;
    }

    /**
     * Retrieves all doctor records from the database.
     */
    public List<Doctor> getListOfDoctors() throws StorageException {
        List<Doctor> doctors = new ArrayList<>();
        String sql = "SELECT * FROM doctors";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql);
             ResultSet rs = pstmt.executeQuery()) {

            while (rs.next()) {
                int id = rs.getInt("user_id"); // the doctors table has no "id" column, its key is user_id
                String name = rs.getString("name");
                String surname = rs.getString("surname");
                String email = rs.getString("email");
                DoctorSpecialty specialty = DoctorSpecialty.valueOf(rs.getString("specialty"));
                Gender gender = Gender.valueOf(rs.getString("gender"));
                AccountStatus accountStatus = AccountStatus.valueOf(rs.getString("account_status"));

                Doctor doctor =  new Doctor(id, name, surname, email, specialty, gender, accountStatus);
                doctors.add(doctor);
            }
        } catch (SQLException e) {
            throw new StorageException("Error retrieving list of doctors", e);
        }
        return doctors;
    }

    /**
     * Retrieves all doctor records with a specified status from the database.
     */
    public List<Doctor> getListOfDoctorsByStatus(AccountStatus status) throws StorageException {
        List<Doctor> doctors = new ArrayList<>();

        // account_status is a column of the doctors table itself, so no JOIN with users is needed
        String sql = "SELECT user_id, name, surname, email, specialty, gender, account_status "
                + "FROM doctors WHERE account_status = ? ORDER BY surname, name";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            // The parameter must be set BEFORE executeQuery(), so the ResultSet goes in its own try block
            pstmt.setString(1, status.name());

            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    int id = rs.getInt("user_id");
                    String name = rs.getString("name");
                    String surname = rs.getString("surname");
                    String email = rs.getString("email");
                    DoctorSpecialty specialty = DoctorSpecialty.valueOf(rs.getString("specialty"));
                    Gender gender = Gender.valueOf(rs.getString("gender"));
                    AccountStatus accountStatus = AccountStatus.valueOf(rs.getString("account_status"));

                    doctors.add(new Doctor(id, name, surname, email, specialty, gender, accountStatus));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error retrieving list of doctors", e);
        }
        return doctors;
    }
    // TODO SEE WHAT ATTRIBUTES CAN A DOCTOR MODIFY

    /**
     * Updates a doctor's specialty.
     */
    public boolean updateSpecialty(int userID, String newSpecialty) throws StorageException {
        String sql = "UPDATE doctors SET specialty = ? WHERE user_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            conn.setAutoCommit(false);
            pstmt.setString(1, newSpecialty);
            pstmt.setInt(2, userID);

            int affectedRows = pstmt.executeUpdate();
            conn.commit();
            return affectedRows > 0;

        } catch (SQLException e) {
            throw new StorageException("Error updating specialty for doctor ID: " + userID, e);
        }
    }

    /**
     * Marks a doctor account as APPROVED (used by the administrator)
     *
     * @return true if a pending doctor with that username was found and approved
     * @throws StorageException if the database fails
     */
    public boolean updateAccountStatusOfDoctor(int userID) throws StorageException {
        String sql = "UPDATE doctors SET account_status = 'APPROVED' "
                + "WHERE user_id = ? AND account_status = 'PENDING_APPROVAL'"; // the column is user_id, not userID
        try (Connection conn = connection.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {

            statement.setInt(1, userID);
            return statement.executeUpdate() == 1;

        } catch (SQLException e) {
            throw new StorageException("Error updating the account status for doctor with user ID: " + userID, e);
        }
    }

    /**
     * Deletes a doctor by their user ID.
     */
    public boolean deleteDoctorByUserId(int userID) throws StorageException {
        String sql = "DELETE FROM doctors WHERE user_id = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            conn.setAutoCommit(false);
            pstmt.setInt(1, userID);

            int affectedRows = pstmt.executeUpdate();
            conn.commit();
            return affectedRows > 0;

        } catch (SQLException e) {
            throw new StorageException("Error deleting doctor with user ID: " + userID, e);
        }
    }

    // TODO IMPLEMENT THE METHOD THAT GETS DOCTORS WHOSE ACCOUNT STATUS IS APPROVED
}