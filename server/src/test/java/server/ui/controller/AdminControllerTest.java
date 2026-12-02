package server.ui.controller;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.exceptions.InvalidInputException;
import server.exceptions.StorageException;
import server.infrastructure.logging.ServerLog;
import server.model.Doctor;
import server.model.User;
import server.model.enums.AccountStatus;
import server.model.enums.DoctorSpecialty;
import server.model.enums.Gender;
import server.model.enums.Role;
import server.infrastructure.network.HospitalServer;
import server.controller.ServerController;
import server.infrastructure.protocol.ServerProtocol;
import server.infrastructure.serverJDBC.ConnectionManagerJDBC;
import server.service.AuthenticationService;
import server.service.MonitoringService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the logic of the administrator window (without opening any window): the administrator account, the
 * password, starting and stopping the server and approving doctors. Every test uses a new temporary database and
 * a free port (0).
 */
class AdminControllerTest {

    private static final char[] ADMIN_PASSWORD = "Admin2026!".toCharArray();

    private Path folder;
    private ConnectionManagerJDBC database;
    private AuthenticationService authenticationService;
    private HospitalServer server;
    private AdminController adminController;

//     private static final String TEST_DOCTOR_PASSWORD = "Doctor2026!";

//    /**
//     * Creates two approved test doctors (password Doctor2026!), so the patient application can test choosing a
//     * doctor before the doctor application is ready. Running it twice does not duplicate them.
//     * @return a short text that says what was done
//     */
//    public String addTestDoctors() {
//        return createTestDoctor("dr.garcia", "Laura", "Garcia", "laura.garcia@tictrack.demo", DoctorSpecialty.NEUROLOGY, Gender.FEMALE)
//                + "\n" + createTestDoctor("dr.martin", "Pablo", "Martin", "pablo.martin@tictrack.demo", DoctorSpecialty.PSYCHIATRY, Gender.MALE);
//    }
//
//    private String createTestDoctor(String username, String name, String surname, String email,
//                                    DoctorSpecialty specialty, Gender gender) {
//        try {
//            if (userManager.getUserByUsername(username) != null) {
//                return username + " already exists";
//            }
//            int userID = authenticationService.registerUser(new User(username, TEST_DOCTOR_PASSWORD, Role.DOCTOR));
//            doctorManager.insertDoctor(new Doctor(userID, name, surname, email, specialty, gender,
//                    AccountStatus.APPROVED));
//            ServerLog.info("Test doctor " + userID + " created (" + username + ")");
//            return username + " created (doctor " + userID + ")";
//        } catch (StorageException | IllegalArgumentException | IllegalStateException e) {
//            return "cannot create " + username + ": " + e.getMessage();
//        }
//    }

    @BeforeEach
    void createController() throws Exception {
        folder = Files.createTempDirectory("tictrack-admin-test");
        database = new ConnectionManagerJDBC(folder.resolve("test.db"));
        authenticationService = new AuthenticationService(database.getUserManager(), database.getDoctorManager(),
                database.getPatientManager());
        ClinicalService clinicalService = new ClinicalService(database.getSignManager(), database.getSessionManager());
        MonitoringService storageService = new MonitoringService(folder.resolve("recordings"),
                database.getSessionManager(), database.getPatientManager());
        ServerProtocol serverProtocol = new ServerProtocol();
        server = new HospitalServer(0, () -> new ServerController(serverProtocol, authenticationService,
                clinicalService, storageService));
        adminController = new AdminController(database, authenticationService, server); // no AppFrame: no windows
    }

    @AfterEach
    void stopAndDelete() throws Exception {
        adminController.stopServer();
        Thread.sleep(100);
        try (Stream<Path> paths = Files.walk(folder)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    void firstStartCreatesTheAdministratorWithAHashedPassword() throws Exception {
        assertFalse(adminController.adminAccountExists(), "A new database has no administrator");

        adminController.createAdminAccount(ADMIN_PASSWORD, ADMIN_PASSWORD);

        assertTrue(adminController.adminAccountExists());
        User admin = database.getUserManager().getUserByUsername(AdminController.ADMIN_USERNAME);
        assertEquals(Role.ADMIN, admin.getRole());
        assertTrue(adminController.checkAdminPassword(ADMIN_PASSWORD));
        assertFalse(adminController.checkAdminPassword("admin2026!".toCharArray()), "Passwords are case sensitive");
    }

    @Test
    void administratorPasswordMustBeRepeatedAndLongEnough() {
        assertThrows(InvalidInputException.class,
                () -> adminController.createAdminAccount("Admin2026!".toCharArray(), "Admin2027!".toCharArray()));
        assertThrows(InvalidInputException.class,
                () -> adminController.createAdminAccount("short".toCharArray(), "short".toCharArray()));
        assertFalse(adminController.adminAccountExists());
    }

    @Test
    void passwordCanBeChangedOnlyWithTheCurrentOne() throws Exception {
        adminController.createAdminAccount(ADMIN_PASSWORD, ADMIN_PASSWORD);
        char[] newPassword = "NewAdmin2026!".toCharArray();

        assertThrows(InvalidInputException.class,
                () -> adminController.changeAdminPassword("wrong-password".toCharArray(), newPassword, newPassword));

        adminController.changeAdminPassword(ADMIN_PASSWORD, newPassword, newPassword);
        assertTrue(adminController.checkAdminPassword(newPassword));
        assertFalse(adminController.checkAdminPassword(ADMIN_PASSWORD), "The old password must not work any more");
    }

    @Test
    void loginStartsTheServerAndStopServerStopsIt() throws Exception {
        adminController.createAdminAccount(ADMIN_PASSWORD, ADMIN_PASSWORD);

        assertFalse(adminController.login("wrong-password".toCharArray()));
        assertFalse(adminController.isServerRunning(), "A wrong password must not start the server");

        assertTrue(adminController.login(ADMIN_PASSWORD));
        assertTrue(adminController.isServerRunning(), "After the login, patients can connect");
        assertTrue(adminController.getPort() > 0);

        adminController.stopServer();
        assertFalse(adminController.isServerRunning());

        assertTrue(adminController.startServer(), "The server can be started again");
        assertTrue(adminController.isServerRunning());
    }

    @Test
    void administratorApprovesWaitingDoctors() throws Exception {
        int doctorID = authenticationService.registerUser(new User("dr.perez", "Doctor2026!", Role.DOCTOR));
        database.getDoctorManager().insertDoctor(new Doctor(doctorID, "Juan", "Perez", "juan@tictrack.demo",
                DoctorSpecialty.NEUROLOGY, Gender.MALE, AccountStatus.PENDING_APPROVAL));

        assertTrue(doctorManager.approveDoctor(doctorID));
        assertFalse(doctorManager.approveDoctor(doctorID), "An approved doctor is not waiting any more");
        assertEquals(AccountStatus.APPROVED, adminController.getDoctors().get(0).getStatus());
    }

    @Test
    void testDoctorsAreCreatedOnlyOnce() {
        adminController.addTestDoctors();
        String secondTime = adminController.addTestDoctors();

        List<Doctor> doctors = doctorManager.getDoctors();
        assertEquals(2, doctors.size());
        assertTrue(doctors.stream().allMatch(doctor -> doctor.getStatus() == AccountStatus.APPROVED));
        assertTrue(secondTime.contains("already exists"));
    }
}
