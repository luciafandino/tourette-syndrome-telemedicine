package server.ui.controller;

import server.exceptions.InvalidInputException;
import server.exceptions.StorageException;
import server.model.Doctor;
import server.model.User;
import server.model.enums.AccountStatus;
import server.model.enums.DoctorSpecialty;
import server.model.enums.Gender;
import server.model.enums.Role;
import server.infrastructure.network.ClientHandler;
import server.infrastructure.network.HospitalServer;
import server.infrastructure.logging.ServerLog;
import server.infrastructure.serverJDBC.ConnectionManagerJDBC;
import server.service.AuthenticationService;
import server.InputValidator;
import server.infrastructure.security.PasswordHasher;
import server.ui.view.AdminLoginPanel;
import server.ui.view.AdminMainPanel;
import server.ui.view.AppFrame;

import javax.swing.*;
import javax.swing.event.AncestorEvent;
import javax.swing.event.AncestorListener;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Controller of the administrator window of the server. The views (AdminLoginPanel, AdminMainPanel, AppFrame) only
 * show things and call this class; this class talks to the database, the services and the HospitalServer.
 * <p>
 * Rules that are applied here:
 * <ul>
 *     <li>To stop the server, the administrator password must be given.</li>
 *     <li>Before stopping, we check whether there are clients connected and ask for a confirmation.</li>
 * </ul>
 * The administrator account is the user "admin" (role ADMIN) of the users table. Its password is stored like
 * every other password: PBKDF2 hash + salt. The first time the server starts there is no admin, so the login
 * screen asks the administrator to create the password.
 */
public class AdminController {

    public static final String ADMIN_USERNAME = "admin";
    private static final String TEST_DOCTOR_PASSWORD = "Doctor2026!";
    private static final String LOGIN_CARD = "LOGIN";
    private static final String MAIN_CARD = "ADMIN_MAIN_DASHBOARD";

    private final ConnectionManagerJDBC database;
    private final AuthenticationService authenticationService;
    private final HospitalServer server;

    private AppFrame appFrame;
    private AdminLoginPanel loginPanel;
    private AdminMainPanel mainPanelAdmin;
    private User loggedInAdmin;

    /**
     * @param database              the SQLite database (users and doctors are read from it)
     * @param authenticationService creates accounts with hashed passwords
     * @param server                the hospital server that this window starts and stops
     */
    public AdminController(ConnectionManagerJDBC database, AuthenticationService authenticationService, HospitalServer server) {
        this.database = Objects.requireNonNull(database, "The database cannot be null");
        this.authenticationService = Objects.requireNonNull(authenticationService, "The authentication service cannot be null");
        this.server = Objects.requireNonNull(server, "The server cannot be null");
    }

    public void setAppFrame(AppFrame appFrame) {
        this.appFrame = appFrame;
    }

    // Navigation between the screens (cards of the AppFrame)

    /** Shows the login screen. The first time (no admin account yet) it asks to create the password */
    public void showLoginScreen() {
        if (appFrame == null) {
            return;
        }
        if (loginPanel != null) {
            appFrame.removeCard(loginPanel); // a new panel, so the password fields are always empty
        }
        loginPanel = new AdminLoginPanel(this, !adminAccountExists());
        appFrame.addCard(loginPanel, LOGIN_CARD);
        appFrame.showScreen(LOGIN_CARD);
    }

    /** Shows the dashboard (it is created the first time and reused after a logout) */
    public void showMainPanelAdmin() {
        if (appFrame == null) {
            return;
        }
        if (mainPanelAdmin == null) {
            mainPanelAdmin = new AdminMainPanel(this, loggedInAdmin);
            appFrame.addCard(mainPanelAdmin, MAIN_CARD);
        }
        mainPanelAdmin.startRefreshing();
        appFrame.showScreen(MAIN_CARD);
    }

    // Administrator account

    /** @return true if the "admin" account already exists in the database */
    public boolean adminAccountExists() {
        try {
            return database.getUserManager().getUserByUsername(ADMIN_USERNAME) != null;
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot read the users of the database", e);
        }
    }

    /**
     * First start: creates the "admin" account. The password is hashed by AuthenticationService.registerUser.
     * @throws InvalidInputException if the two passwords are different or the password is too short
     */
    public void createAdminAccount(char[] password, char[] repeatedPassword) throws InvalidInputException {
        String first = new String(password);
        if (!first.equals(new String(repeatedPassword))) {
            throw new InvalidInputException("password", "the two passwords are different");
        }
        InputValidator.checkPassword("password", first); // at least 8 characters
        if (adminAccountExists()) {
            throw new IllegalStateException("The administrator account already exists");
        }
        authenticationService.registerUser(new User(ADMIN_USERNAME, first, Role.ADMIN));
        ServerLog.info("Administrator account created");
    }

    /** @return true if the password is the one of the "admin" account (checked against its PBKDF2 hash) */
    public boolean checkAdminPassword(char[] password) {
        try {
            User admin = database.getUserManager().getUserByUsernameAndPassword(ADMIN_USERNAME, new String(password));
            return admin != null && admin.getRole() == Role.ADMIN;
        } catch (StorageException e) {
            ServerLog.error("Cannot check the administrator password: " + e.getMessage());
            return false;
        }
    }

    /**
     * Logs the administrator in, shows the dashboard and starts the server (patients can connect right away).
     * @return false if the password is wrong
     */
    public boolean login(char[] password) {
        if (!checkAdminPassword(password)) {
            ServerLog.error("Wrong administrator password in the admin window");
            return false;
        }
        try {
            loggedInAdmin = database.getUserManager().getUserByUsername(ADMIN_USERNAME);
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot read the administrator account", e);
        }
        ServerLog.info("Administrator logged in");
        showMainPanelAdmin();
        startServer();
        return true;
    }

    /** Closes the dashboard and goes back to the login screen. The server keeps running for the patients */
    public void logout() {
        loggedInAdmin = null;
        if (mainPanelAdmin != null) {
            mainPanelAdmin.stopRefreshing();
        }
        ServerLog.info("Administrator logged out (the server keeps running)");
        showLoginScreen();
    }

    /**
     * Changes the administrator password (the "Change password" button of the dashboard).
     * @throws InvalidInputException if the current password is wrong, or the new one is too short or not repeated well
     */
    public void changeAdminPassword(char[] currentPassword, char[] newPassword, char[] repeatedPassword) throws InvalidInputException {
        if (!checkAdminPassword(currentPassword)) {
            throw new InvalidInputException("current password", "it is not correct");
        }
        String first = new String(newPassword);
        if (!first.equals(new String(repeatedPassword))) {
            throw new InvalidInputException("new password", "the two passwords are different");
        }
        InputValidator.checkPassword("new password", first);
        try {
            User admin = database.getUserManager().getUserByUsername(ADMIN_USERNAME);
            String salt = PasswordHasher.newSalt(); // a new salt every time the password changes
            database.getUserManager().updatePassword(admin.getUserID(), PasswordHasher.hash(first, salt), salt);
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot save the new password", e);
        }
        ServerLog.info("Administrator password changed");
    }

    public User getLoggedInAdmin() {
        return loggedInAdmin;
    }

    // Server: start and stop

    /** Starts the server if it is not running. If the port is busy, the administrator sees an error message */
    public boolean startServer() {
        if (server.isRunning()) {
            return true;
        }
        try {
            server.start();
            return true;
        } catch (IOException e) {
            ServerLog.error("The server cannot open port " + server.getPortNumber() + ": " + e.getMessage());
            showError("The server cannot open port " + server.getPortNumber() + ".\n"
                    + "Is another TicTrack server (ServerMain or AdminApp) already running?\n\n" + e.getMessage());
            return false;
        }
    }

    /**
     * "Stop server" button: asks for the administrator password and, if patients are connected, for a confirmation.
     * @return true if the server was stopped
     */
    public boolean requestStopServer() {
        if (!server.isRunning()) {
            return true;
        }
        if (!askPasswordAndConfirm("stop the server")) {
            return false;
        }
        stopServer();
        return true;
    }

    /**
     * The window is being closed (the X): the same checks as "Stop server", and then the program ends.
     * If the administrator cancels, the window and the server stay open.
     */
    public void requestExit() {
        if (server.isRunning() && !askPasswordAndConfirm("stop the server and close the program")) {
            return;
        }
        stopServer();
        if (mainPanelAdmin != null) {
            mainPanelAdmin.stopRefreshing();
        }
        ServerLog.setListener(null);
        if (appFrame != null) {
            appFrame.dispose();
        }
        System.exit(0);
    }

    /** Stops the server without asking (the dialogs have already been answered). Connected clients are closed */
    public void stopServer() {
        if (!server.isRunning()) {
            return;
        }
        try {
            server.stop(true);
            ServerLog.info("Server stopped by the administrator");
        } catch (IOException e) {
            ServerLog.error("Error while stopping the server: " + e.getMessage());
        }
    }

    public boolean isServerRunning() {
        return server.isRunning();
    }

    public int getPort() {
        return server.getPortNumber();
    }

    public List<ClientHandler> getConnectedClients() {
        return server.getActiveClients();
    }

    /**
     * @return the IPv4 addresses of this computer in the local network (for example 192.168.1.34). A patient on
     * another computer must write one of them in the patient application instead of "localhost".
     */
    public List<String> getServerAddresses() {
        List<String> addresses = new ArrayList<>();
        try {
            for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!networkInterface.isUp() || networkInterface.isLoopback() || networkInterface.isVirtual()) {
                    continue;
                }
                for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                    if (address instanceof Inet4Address) {
                        addresses.add(address.getHostAddress());
                    }
                }
            }
        } catch (SocketException e) {
            ServerLog.error("Cannot read the network addresses: " + e.getMessage());
        }
        return addresses;
    }

    // Doctors (the administrator approves the doctor accounts)

    /** @return all the doctors with their account status */
    public List<Doctor> getDoctors() {
        try {
            return database.getDoctorManager().getListOfDoctors();
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot read the doctors", e);
        }
    }

    /**
     * Approves a doctor account that is waiting (PENDING_APPROVAL). Only approved doctors appear in GET_DOCTORS.
     * @return false if that doctor does not exist or was not waiting for approval
     */
    public boolean approveDoctor(int doctorID) {
        try {
            boolean approved = database.getDoctorManager().updateAccountStatusOfDoctor(doctorID);
            if (approved) {
                ServerLog.info("Doctor " + doctorID + " approved by the administrator");
            }
            return approved;
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot approve the doctor", e);
        }
    }

    /**
     * Creates two approved test doctors (password Doctor2026!), so the patient application can test choosing a
     * doctor before the doctor application is ready. Running it twice does not duplicate them.
     * @return a short text that says what was done
     */
    public String addTestDoctors() {
        return createTestDoctor("dr.garcia", "Laura", "Garcia", "laura.garcia@tictrack.demo", DoctorSpecialty.NEUROLOGY, Gender.FEMALE)
                + "\n" + createTestDoctor("dr.martin", "Pablo", "Martin", "pablo.martin@tictrack.demo", DoctorSpecialty.PSYCHIATRY, Gender.MALE);
    }

    private String createTestDoctor(String username, String name, String surname, String email,
                                    DoctorSpecialty specialty, Gender gender) {
        try {
            if (database.getUserManager().getUserByUsername(username) != null) {
                return username + " already exists";
            }
            int userID = authenticationService.registerUser(new User(username, TEST_DOCTOR_PASSWORD, Role.DOCTOR));
            database.getDoctorManager().insertDoctor(new Doctor(userID, name, surname, email, specialty, gender,
                    AccountStatus.APPROVED));
            ServerLog.info("Test doctor " + userID + " created (" + username + ")");
            return username + " created (doctor " + userID + ")";
        } catch (StorageException | IllegalArgumentException | IllegalStateException e) {
            return "cannot create " + username + ": " + e.getMessage();
        }
    }

    // Dialogs

    /**
     * Asks for the administrator password and, if patients are connected, for a confirmation.
     * @param action what will happen, for example "stop the server"
     * @return true if the password is right and the administrator confirmed
     */
    private boolean askPasswordAndConfirm(String action) {
        JPasswordField passwordField = new JPasswordField(15);
        focusWhenShown(passwordField);
        int option = JOptionPane.showConfirmDialog(appFrame,
                new Object[]{"Administrator password needed to " + action + ":", passwordField},
                "TicTrack server", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (option != JOptionPane.OK_OPTION) {
            return false;
        }
        char[] password = passwordField.getPassword();
        boolean correct = checkAdminPassword(password);
        Arrays.fill(password, '\0'); // we do not keep the password in memory longer than needed
        if (!correct) {
            ServerLog.error("Wrong administrator password: the server was not stopped");
            showError("Wrong password. The server keeps running.");
            return false;
        }

        int connected = server.getConnectedClientCount();
        if (connected > 0) {
            int answer = JOptionPane.showConfirmDialog(appFrame,
                    "There are " + connected + " connected client(s) (patients or doctors).\nIf you continue they will be disconnected.\n\nContinue?",
                    "Connected clients", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            return answer == JOptionPane.YES_OPTION;
        }
        return true;
    }

    /** JOptionPane gives the focus to its buttons: this puts the cursor in the password field instead */
    private static void focusWhenShown(JComponent component) {
        component.addAncestorListener(new AncestorListener() {
            @Override
            public void ancestorAdded(AncestorEvent event) {
                SwingUtilities.invokeLater(component::requestFocusInWindow);
            }

            @Override
            public void ancestorRemoved(AncestorEvent event) {
            }

            @Override
            public void ancestorMoved(AncestorEvent event) {
            }
        });
    }

    private void showError(String message) {
        if (appFrame != null) {
            JOptionPane.showMessageDialog(appFrame, message, "TicTrack server", JOptionPane.ERROR_MESSAGE);
        }
    }
}