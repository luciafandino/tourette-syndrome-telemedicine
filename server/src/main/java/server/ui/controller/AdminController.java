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
import server.service.AdminService;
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

    public static final String ADMIN_USERNAME = AdminService.ADMIN_USERNAME;
    private static final String TEST_DOCTOR_PASSWORD = "Doctor2026!";

    private static final String LOGIN_CARD = "LOGIN";
    private static final String MAIN_CARD = "ADMIN_MAIN_DASHBOARD";

    private final AdminService adminService;
    private final ConnectionManagerJDBC database;
    private final AuthenticationService authenticationService;
    private final HospitalServer server;

    private AppFrame appFrame;
    private AdminLoginPanel loginPanel;
    private AdminMainPanel mainPanelAdmin;
    private User loggedInAdmin;

    /**
     * @param database the SQLite database (users and doctors are read from it)
     * @param authenticationService creates accounts with hashed passwords
     * @param server the hospital server that this window starts and stops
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

    /** Closes the dashboard and goes back to the login screen. The server keeps running for the patients */
    public void logout() {
        loggedInAdmin = null;
        if (mainPanelAdmin != null) {
            mainPanelAdmin.stopRefreshing();
        }
        ServerLog.info("Administrator logged out (the server keeps running)");
        showLoginScreen();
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

    // TODO THIS METHOD??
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