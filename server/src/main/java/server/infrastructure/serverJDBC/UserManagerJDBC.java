package server.infrastructure.serverJDBC;

import server.exceptions.StorageException;
import server.model.User;
import server.model.enums.Role;
import server.infrastructure.security.PasswordHasher;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

public class UserManagerJDBC {

    private final ConnectionManagerJDBC connection;

    public UserManagerJDBC(ConnectionManagerJDBC connection) {
        this.connection = connection;
    }

    /**
     * Register a new user in the DB. The parameters are all strings since the protocol is text-based.
     * @param user User object to be introduced in the DB.
     * @throws StorageException if there is a problem adding the user to the DB.
     */
    public boolean register(User user, String passwordHash, String salt) throws StorageException {
        // Guard clauses
        Objects.requireNonNull(user, "The user cannot be null");
        if(user.getUserID() != null){
            throw new IllegalArgumentException("The user already has an ID");
        }

        // Insert the information that we have until now
        String sql = "INSERT INTO users (username, password_hash, salt, role) VALUES (?, ?, ?, ?)";

        // We create the monitoring session record (row) and retrieve from the database the automatically-generated id
        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {

            pstmt.setString(1, user.getUsername());
            pstmt.setString(2, passwordHash);
            pstmt.setString(3, salt);
            pstmt.setString(4, user.getRole().name()); // 'ADMIN', 'DOCTOR', 'PATIENT'

            // We execute the INSERT operation making use of the method "executeUpdate" and obtain the amount of rows that were changed when executing the query
            int affectedRows = pstmt.executeUpdate();
            // TODO SHOULD WE SEND BACK THE CREATED OBJECT WITH THE ASSIGNED IDs? / call the setter for the ID?

            // If no rows were affected, then it means that the operation failed and we return false
            if(affectedRows == 0) {
                return false;
            }

            // Now, we get the generated primary key of the user (the user id, which is assigned by the database), making use of the method "getGeneratedKeys"
            try(ResultSet generatedKeys = pstmt.getGeneratedKeys()){
                if(generatedKeys.next()){
                    int generatedID = generatedKeys.getInt(1);
                    user.setUserID(generatedID); // TODO IS THIS CHEATING --> SHOULD WE SEND A RESPONSE PROTOCOL ANSWER??
                    return true;
                }
            }

            throw  new StorageException("The user was inserted but no ID was returned", new SQLException("Missing generated key"));

        } catch (SQLException e) {
            throw new StorageException("Error inserting user ID: " + user.getUserID(), e);
        }
    }


    /**
     * Method that retrieves a user receiving its username as parameter
     * @param username of the user we want to retrieve
     * @return a User object
     * @throws StorageException if there is a problem retrieving the data.
     */
    public User getUserByUsername(String username) throws StorageException {
        String sql = "SELECT * FROM users WHERE username = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, username);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    int id = rs.getInt("id");
                    String dbUsername = rs.getString("username");
                    String passwordHash = rs.getString("password_hash");
                    String salt = rs.getString("salt");
                    Role role = Role.valueOf(rs.getString("role"));

                    // Return a fully constructed User object (adjust constructor to match your common module POJO)
                    return new User(id, dbUsername, passwordHash, role);
                    // TODO CHANGE THE USER INSTANTIATION
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error finding user by username: " + username, e);
        }
        return null;
    }

    /**
     * Method that retrieves a user receiving its username and password as parameter. The password is never compared
     * as text: we read the stored hash and salt of that username and check the typed password with PasswordHasher.
     * @param username of the user we want to retrieve
     * @param password typed by the user (plain text, only used to compute its hash)
     * @return the User object (without the password hash), or null if the username does not exist or the password is wrong
     * @throws StorageException if there is a problem retrieving the data.
     */
    public User getUserByUsernameAndPassword(String username, String password) throws StorageException {
        // NOTE: the table has no "password" column, only password_hash and salt (passwords are never stored as text)
        String sql = "SELECT id, username, password_hash, salt, role FROM users WHERE username = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, username);

            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    String passwordHash = rs.getString("password_hash");
                    String salt = rs.getString("salt");

                    // We hash the typed password with the stored salt and compare it with the stored hash
                    if (!PasswordHasher.matches(password, salt, passwordHash)) {
                        return null; // wrong password
                    }

                    int id = rs.getInt("id");
                    String dbUsername = rs.getString("username");
                    Role role = Role.valueOf(rs.getString("role"));

                    // The hash is not copied into the User object: after the login nobody needs it
                    return new User(id, dbUsername, null, role);
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error finding user by username: " + username, e);
        }
        return null; // the username does not exist
    }

    /**
     * Method that retrieves the role of a user.
     * @param username username of the user whose role we want to get.
     * @return a result set that contains both the id of the user and the role of the user.
     * @throws StorageException if there is a problem retrieving the data of the user.
     */
    public Role getRole(String username) throws StorageException {
        String sql = "SELECT * FROM users WHERE username = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, username);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    User user = mapResultSetToUser(rs);
                    return user.getRole();
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error finding user's role.", e);
        }
        return null;
    }

    /**
     * Replaces the password hash and salt of a user.
     * @return true if the user was found
     * @throws StorageException if the database fails
     */
    public boolean updatePassword(int userId, String passwordHash, String salt) throws StorageException {
        String sql = "UPDATE users SET password_hash = ?, salt = ? WHERE id = ?";
        try (Connection conn = connection.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {

            statement.setString(1, passwordHash);
            statement.setString(2, salt);
            statement.setInt(3, userId);

            return statement.executeUpdate() == 1;

        } catch (SQLException e) {
            throw new StorageException("Error updating the password of user with user ID: " + userId, e);
        }
    }

    /**
     * @return the user with that username (with the name from the patients or doctors table),
     *         or an empty Optional if it does not exist
     * @throws StorageException if the database fails
     */
    public User findByUsername(String username) throws StorageException {
        // LEFT JOIN: a user has a row in patients OR in doctors
        String sql = "SELECT u.id, u.username, u.password_hash, u.salt, u.role "
                + "FROM users u "
                + "LEFT JOIN patients p ON p.user_id = u.id "
                + "LEFT JOIN doctors d ON d.user_id = u.id "
                + "WHERE u.username = ?";

        try (Connection conn = connection.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, username);

            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return mapResultSetToUser(rs);
                }
            }
        } catch (SQLException e) {
            throw new StorageException("Error fetching user with username: " + username, e);
        }
        return null;
    }

    /**
     * Deletes a user account. It is used to undo the first half of a doctor registration when the doctor data could
     * not be saved, so the username is not blocked by an account without a doctor. The doctors and patients rows of
     * this user are deleted too (ON DELETE CASCADE).
     * @param userID ID of the user.
     * @return true if the user existed and was deleted.
     * @throws StorageException if the database fails.
     */
    public boolean deleteUser(int userID) throws StorageException {
        String sql = "DELETE FROM users WHERE id = ?";
        try (Connection conn = connection.getConnection();
             PreparedStatement statement = conn.prepareStatement(sql)) {

            statement.setInt(1, userID);
            return statement.executeUpdate() == 1;

        } catch (SQLException e) {
            throw new StorageException("Error deleting the user with user ID: " + userID, e);
        }
    }

    /**
     * @return true if a user with that username exists
     * @throws StorageException if the database fails
     */
    public boolean exists(String username) throws StorageException {
        return findByUsername(username) != null;
    }

    /**
     * Helper method to map a ResultSet row to a Patient POJO.
     */
    private User mapResultSetToUser(ResultSet rs) throws SQLException {
        int id = rs.getInt("id"); // the column of the users table is "id", not "user_id"
        String username = rs.getString("username");
        String password = rs.getString("password_hash"); // there is no "password" column, only its hash
        Role role = Role.valueOf(rs.getString("role"));

        return new User(id, username, password, role);
    }
}
