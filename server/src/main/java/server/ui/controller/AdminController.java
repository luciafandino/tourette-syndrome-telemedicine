package server.ui.controller;

import server.exceptions.InvalidInputException;
import server.model.User;
import server.infrastructure.network.ClientHandler;
import server.infrastructure.network.HospitalServer;
import server.infrastructure.logging.ServerLog;
import server.service.AdminService;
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
 * show things and call this class.
 */
public class AdminController {

    private static final String LOGIN_CARD = "LOGIN";
    private static final String MAIN_CARD = "ADMIN_MAIN_DASHBOARD";

    private final AdminService adminService;
    private final HospitalServer server;

    private AppFrame appFrame;
    private AdminLoginPanel loginPanel;
    private AdminMainPanel mainPanelAdmin;
    private User loggedInAdmin;

    /**
     * @param server the hospital server that this window starts and stops
     * @param adminService AdminService object that implements the calls to the database.
     */
    public AdminController(HospitalServer server, AdminService adminService) {
        this.server = Objects.requireNonNull(server, "The server cannot be null");
        this.adminService = Objects.requireNonNull(adminService, "The adminService cannot be null");
    }

    public void setAppFrame(AppFrame appFrame) {
        this.appFrame = appFrame;
    }

    // Navigation between the screens (cards of the AppFrame)

    /** Shows the login screen. The first time (no admin account yet) it asks to create the password */
    public void showLoginPanel() {
        if (appFrame == null) {
            return;
        }
        if (loginPanel != null) {
            appFrame.removeCard(loginPanel); // a new panel, so the password fields are always empty
        }
        loginPanel = new AdminLoginPanel(this, !adminService.adminAccountExists());
        appFrame.addCard(loginPanel, LOGIN_CARD);
        appFrame.showScreen(LOGIN_CARD);
    }

    /** Shows the dashboard (it is created the first time and reused after a logout) */
    public void showAdminMainPanel() {
        if (appFrame == null) {
            return;
        }
        if (mainPanelAdmin == null) {
            mainPanelAdmin = new AdminMainPanel(this, adminService, loggedInAdmin);
            appFrame.addCard(mainPanelAdmin, MAIN_CARD);
        }
        mainPanelAdmin.startRefreshing();
        appFrame.showScreen(MAIN_CARD);
    }

    /**
     * Getter for the AdminService object.
     * @return an object of type AdminService.
     */
    public AdminService getAdminService() {
        return adminService;
    }

    // Administrator account

    /**
     * First start: creates the administrator account (the service checks the passwords and saves the account).
     * NOTE: right after this, AdminLoginPanel calls login() with the same password.
     * @param password password typed by the administrator
     * @param repeatedPassword the same password typed again
     * @throws InvalidInputException if the two passwords are different
     */
    public void createAdminAccount(char[] password, char[] repeatedPassword) throws InvalidInputException {
        adminService.createAdminAccount(password, repeatedPassword);
    }

    /**
     * Logs the administrator in. If the password is correct, it shows the dashboard and starts the server, so that
     * patients can connect right away.
     * NOTE: AdminService.login() only checks the password against the database. Changing the screen and starting the
     * server is the job of the controller.
     * @param password password typed by the administrator
     * @return true if the password is correct or false otherwise
     */
    public boolean login(char[] password) {
        User admin = adminService.login(password); // returns null if the password is wrong
        if (admin == null) {
            return false; // the login panel shows "Wrong password"
        }
        loggedInAdmin = admin;
        showAdminMainPanel(); // changes the screen to the dashboard
        startServer(); // from now on, patients and doctors can connect
        return true;
    }

    /** Closes the dashboard and goes back to the login screen. The server keeps running for the patients */
    public void logout() {
        loggedInAdmin = null;
        if (mainPanelAdmin != null) {
            mainPanelAdmin.stopRefreshing();
        }
        ServerLog.info("Administrator logged out (the server keeps running)");
        showLoginPanel();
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
        boolean correct = adminService.checkAdminPassword(password);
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