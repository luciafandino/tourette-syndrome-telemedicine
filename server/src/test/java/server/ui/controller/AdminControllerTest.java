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
import server.service.*;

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
    private AdminService adminService;
    private DoctorService doctorService;
    private PatientService patientService;


    @BeforeEach
    void createController() throws Exception {
        folder = Files.createTempDirectory("tictrack-admin-test");
        database = new ConnectionManagerJDBC(folder.resolve("test.db"));
        authenticationService = new AuthenticationService(database.getUserManager(), database.getDoctorManager(),
                database.getPatientManager());
        patientService = new PatientService(database.getDoctorManager(), database.getPatientManager());
        doctorService = new DoctorService(database.getDoctorManager(), database.getPatientManager(),
                database.getSignManager(), database.getSessionManager());
        SignalFileGenerator signalFileGenerator = new SignalFileGenerator(folder.resolve("recordings"));
        MonitoringService monitoringService = new MonitoringService(database.getSessionManager(), database.getSignManager(),
                database.getPatientManager(), signalFileGenerator);

        ServerProtocol serverProtocol = new ServerProtocol();
        server = new HospitalServer(0, serverProtocol, authenticationService, patientService, doctorService,
                monitoringService);
        adminService = new AdminService(database.getUserManager(), database.getDoctorManager(), authenticationService);
        adminController = new AdminController(server, adminService);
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
        assertFalse(adminService.adminAccountExists(), "A new database has no administrator");

        adminController.createAdminAccount(ADMIN_PASSWORD, ADMIN_PASSWORD);

        assertTrue(adminService.adminAccountExists());
        User admin = database.getUserManager().getUserByUsername(AdminService.ADMIN_USERNAME);
        assertEquals(Role.ADMIN, admin.getRole());
        assertTrue(adminService.checkAdminPassword(ADMIN_PASSWORD));
        assertFalse(adminService.checkAdminPassword("admin2026!".toCharArray()), "Passwords are case sensitive");
    }

    @Test
    void administratorPasswordMustBeRepeatedAndLongEnough() {
        assertThrows(InvalidInputException.class,
                () -> adminController.createAdminAccount("Admin2026!".toCharArray(), "Admin2027!".toCharArray()));
        assertThrows(InvalidInputException.class,
                () -> adminController.createAdminAccount("short".toCharArray(), "short".toCharArray()));
        assertFalse(adminService.adminAccountExists());
    }

    @Test
    void passwordCanBeChangedOnlyWithTheCurrentOne() throws Exception {
        adminController.createAdminAccount(ADMIN_PASSWORD, ADMIN_PASSWORD);
        char[] newPassword = "NewAdmin2026!".toCharArray();

        assertThrows(InvalidInputException.class,
                () -> adminService.changeAdminPassword("wrong-password".toCharArray(), newPassword, newPassword));

        adminService.changeAdminPassword(ADMIN_PASSWORD, newPassword, newPassword);
        assertTrue(adminService.checkAdminPassword(newPassword));
        assertFalse(adminService.checkAdminPassword(ADMIN_PASSWORD), "The old password must not work any more");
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

        assertTrue(adminService.approveDoctor(doctorID));
        assertFalse(adminService.approveDoctor(doctorID), "An approved doctor is not waiting any more");
        assertEquals(AccountStatus.APPROVED, adminService.getDoctors().get(0).getStatus());
    }
}
