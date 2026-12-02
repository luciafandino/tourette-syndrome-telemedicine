package server.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.model.Patient;
import server.model.User;
import server.model.enums.Gender;
import server.model.enums.Role;
import server.infrastructure.serverJDBC.ConnectionManagerJDBC;
import server.infrastructure.serverJDBC.DoctorManagerJDBC;
import server.infrastructure.serverJDBC.PatientManagerJDBC;
import server.infrastructure.serverJDBC.UserManagerJDBC;
import server.infrastructure.security.PasswordHasher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests registration and login of AuthenticationService against a real, temporary SQLite database.
 * They check that passwords are stored only as salt + PBKDF2 hash, and that login works with that hash.
 * Every test starts with a new empty database file that is deleted at the end.
 */
class AuthenticationServiceLoginTest {

    private static final String PASSWORD = "Tics2026!";

    private Path databaseFile;
    private ConnectionManagerJDBC connectionManager;
    private AuthenticationService authenticationService;

    @BeforeEach
    void createEmptyDatabase() throws Exception {
        databaseFile = Files.createTempFile("tictrack-test-", ".db");
        Files.delete(databaseFile); // ConnectionManagerJDBC creates the file and the 5 tables by itself
        connectionManager = new ConnectionManagerJDBC(databaseFile);
        authenticationService = new AuthenticationService(new UserManagerJDBC(connectionManager),
                new DoctorManagerJDBC(connectionManager), new PatientManagerJDBC(connectionManager));
    }

    @AfterEach
    void deleteDatabase() throws IOException {
        // WAL mode also creates the -wal and -shm files next to the database
        Files.deleteIfExists(databaseFile);
        Files.deleteIfExists(Path.of(databaseFile + "-wal"));
        Files.deleteIfExists(Path.of(databaseFile + "-shm"));
    }

    @Test
    void allFiveTablesAreCreated() throws Exception {
        try (Connection connection = connectionManager.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name IN "
                             + "('users', 'doctors', 'patients', 'signs_and_symptoms', 'monitoring_sessions')");
             ResultSet result = statement.executeQuery()) {
            assertTrue(result.next());
            assertEquals(5, result.getInt(1), "The 5 tables must exist (monitoring_sessions included)");
        }
    }

    @Test
    void registrationStoresOnlySaltAndHash() throws Exception {
        int userId = authenticationService.registerUser(new User("ana", PASSWORD, Role.PATIENT));
        assertTrue(userId > 0);

        try (Connection connection = connectionManager.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT password_hash, salt FROM users WHERE id = ?")) {
            statement.setInt(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                String storedHash = result.getString("password_hash");
                String storedSalt = result.getString("salt");

                assertFalse(storedHash.contains(PASSWORD), "The password must never be stored as text");
                assertFalse(storedSalt.isBlank(), "Every user must have a salt");
                assertTrue(PasswordHasher.matches(PASSWORD, storedSalt, storedHash), "The hash must belong to the password");
            }
        }
    }

    @Test
    void sameUsernameCannotRegisterTwice() {
        authenticationService.registerUser(new User("ana", PASSWORD, Role.PATIENT));
        assertThrows(IllegalArgumentException.class,
                () -> authenticationService.registerUser(new User("ana", "Other2026!", Role.PATIENT)));
    }

    @Test
    void loginWithCorrectPasswordReturnsThePatient() throws Exception {
        int userId = authenticationService.registerUser(new User("ana", PASSWORD, Role.PATIENT));
        authenticationService.registerPatient(new Patient(userId, "Ana", "Garcia", "ana@example.com",
                LocalDate.of(2004, 3, 15), "600123456", Gender.FEMALE));

        Patient patient = authenticationService.loginPatient("ana", PASSWORD);

        assertNotNull(patient, "A correct login must return the patient");
        assertEquals(userId, patient.getPatientID());
        assertEquals("Ana", patient.getName());
    }

    @Test
    void wrongPasswordIsRejected() {
        authenticationService.registerUser(new User("ana", PASSWORD, Role.PATIENT));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> authenticationService.loginPatient("ana", "tics2026!"));
        assertEquals("Wrong username or password", error.getMessage());
    }

    @Test
    void unknownUsernameGetsTheSameMessage() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> authenticationService.loginPatient("nobody", PASSWORD));
        assertEquals("Wrong username or password", error.getMessage(),
                "The message must not reveal whether the username exists");
    }

    @Test
    void doctorCannotLogInThroughThePatientApp() {
        authenticationService.registerUser(new User("drlopez", PASSWORD, Role.DOCTOR));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> authenticationService.loginPatient("drlopez", PASSWORD));
        assertEquals("This account is not a patient account", error.getMessage());
    }
}
