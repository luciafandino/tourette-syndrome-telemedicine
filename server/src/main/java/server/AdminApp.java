package server;

import server.exceptions.StorageException;
import server.infrastructure.network.HospitalServer;
import server.infrastructure.protocol.ServerProtocol;
import server.infrastructure.serverJDBC.ConnectionManagerJDBC;
import server.service.AdminService;
import server.service.AuthenticationService;
import server.service.DoctorService;
import server.service.MonitoringService;
import server.service.PatientService;
import server.service.SignalFileGenerator;
import server.ui.controller.AdminController;
import server.ui.view.AppFrame;

import javax.swing.*;
import java.nio.file.Path;

/**
 * Starts the TicTrack hospital server with a graphical window for the administrator (the GUI version of ServerMain).
 * <ol>
 *     <li>Opens the database and creates the services (shared by all the patients).</li>
 *     <li>Creates the HospitalServer (not started yet).</li>
 *     <li>Shows the login window. After a correct login (or after creating the administrator the first time),
 *     the dashboard opens and the server starts accepting patients on port 9000 (TLS 1.3).</li>
 * </ol>
 * Run only one server at a time (AdminApp OR ServerMain): both use port 9000 and the same database.
 * An optional argument changes the port, for example {@code 9100}.
 */
public class AdminApp {

    private static final int DEFAULT_PORT = 9000;
    private static final Path RECORDINGS_FOLDER = Path.of("server", "recordings");

    public static void main(String[] args) {
        final int port = readPort(args);

        // Rule: always create Swing components on the Event Dispatch Thread
        // NOTE: we use an anonymous class (a Runnable without name) whose run() method contains the code to execute
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                try {
                    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); // the look of the operating system
                } catch (Exception e) {
                    // If it fails, Swing uses its default look: the window still works
                }

                try {
                    // 1. Database and services (ONE object of each, shared by all the clients)
                    ConnectionManagerJDBC database = new ConnectionManagerJDBC();
                    AuthenticationService authenticationService = new AuthenticationService(database.getUserManager(),
                            database.getDoctorManager(), database.getPatientManager());
                    PatientService patientService = new PatientService(database.getDoctorManager(), database.getPatientManager());
                    DoctorService doctorService = new DoctorService(database.getDoctorManager(), database.getPatientManager(),
                            database.getSignManager(), database.getSessionManager());
                    SignalFileGenerator signalFileGenerator = new SignalFileGenerator(RECORDINGS_FOLDER);
                    MonitoringService monitoringService = new MonitoringService(database.getSessionManager(),
                            database.getSignManager(), database.getPatientManager(), signalFileGenerator);
                    AdminService adminService = new AdminService(database.getUserManager(), database.getDoctorManager(),
                            authenticationService);

                    // 2. The server: one ServerProtocol for everybody. HospitalServer creates one new ServerController
                    //for each client that connects
                    ServerProtocol serverProtocol = new ServerProtocol();
                    HospitalServer server = new HospitalServer(port, serverProtocol, authenticationService, patientService,
                            doctorService, monitoringService);

                    // 3. The window (MVC: the controller knows the frame, the views call the controller)
                    AdminController adminController = new AdminController(server, adminService);
                    AppFrame appFrame = new AppFrame(adminController);
                    adminController.setAppFrame(appFrame);
                    adminController.showLoginPanel();
                    appFrame.setVisible(true);

                } catch (StorageException e) {
                    JOptionPane.showMessageDialog(null, "The server cannot open its database:\n" + e.getMessage(),
                            "TicTrack server", JOptionPane.ERROR_MESSAGE);
                }
            }
        });
    }

    private static int readPort(String[] args) {
        if (args.length > 0) {
            try {
                int port = Integer.parseInt(args[0].trim());
                if (port >= 1024 && port <= 65535) {
                    return port;
                }
            } catch (NumberFormatException e) {
                // not a number: we use the default port
            }
            System.err.println("The port must be a number between 1024 and 65535. Using " + DEFAULT_PORT);
        }
        return DEFAULT_PORT;
    }
}