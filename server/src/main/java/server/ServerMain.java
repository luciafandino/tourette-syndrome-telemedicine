package server;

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
import server.controller.ServerController;
import server.infrastructure.logging.ServerLog;
import server.infrastructure.protocol.ServerProtocol;
import server.infrastructure.serverJDBC.ConnectionManagerJDBC;
import server.service.AuthenticationService;
import server.service.MonitoringService;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.List;

/**
 * Starts the TicTrack hospital server and offers a console for the administrator.
 * <p>
 * What happens when it starts:
 * <ol>
 *     <li>The SQLite database is opened (the 5 tables are created the first time).</li>
 *     <li>The services are created. They are shared by all the clients.</li>
 *     <li>If there is no administrator account yet, the console asks for its password (it is stored hashed).</li>
 *     <li>The TLS server opens the port (9000 by default) and accepts patients, one thread per patient.</li>
 *     <li>The console waits for commands: help, status, doctors, approve, add-demo-doctors, stop.</li>
 * </ol>
 * The server can only be stopped with the administrator password; if patients are connected, the console asks for
 * a confirmation first.
 * <p>
 */
public class ServerMain {

    private static final int DEFAULT_PORT = 9000;
    private static final String ADMIN_USERNAME = "admin";
    private static final Path RECORDINGS_FOLDER = Path.of("server", "recordings");
    private static final String DEMO_DOCTOR_PASSWORD = "Doctor2026!";

    private final BufferedReader keyboard = new BufferedReader(new InputStreamReader(System.in));
    private ConnectionManagerJDBC database;
    private AuthenticationService authenticationService;
    private HospitalServer server;

    public static void main(String[] args) {
        int port = DEFAULT_PORT;
        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0].trim());
                if (port < 1024 || port > 65535) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                System.err.println("The port must be a number between 1024 and 65535. Using " + DEFAULT_PORT);
                port = DEFAULT_PORT;
            }
        }
        new ServerMain().run(port);
    }

    /** Starts everything and then reads commands until the server is stopped */
    private void run(int port) {
        System.out.println("=== TicTrack hospital server ===");

        // 1. Database and services (shared by all the clients)
        MonitoringService storageService;
        ClinicalService clinicalService;
        try {
            database = new ConnectionManagerJDBC();
            authenticationService = new AuthenticationService(database.getUserManager(), database.getDoctorManager(),
                    database.getPatientManager());
            clinicalService = new ClinicalService(database.getSignManager(), database.getSessionManager());
            storageService = new MonitoringService(RECORDINGS_FOLDER, database.getSessionManager(),
                    database.getPatientManager());
        } catch (StorageException e) {
            System.err.println("The server cannot start: " + e.getMessage());
            return;
        }
        System.out.println("Signal files folder: " + storageService.getRecordingsFolder());

        // 2. Administrator account (needed to stop the server)
        if (!ensureAdminAccount()) {
            System.err.println("The server needs an administrator account to start.");
            return;
        }

        // 3. Network: one ServerProtocol for everybody, one new ServerController for each client
        ServerProtocol serverProtocol = new ServerProtocol();
        server = new HospitalServer(port, () -> new ServerController(serverProtocol, authenticationService,
                clinicalService, storageService));
        try {
            server.start();
        } catch (IOException e) {
            System.err.println("The server cannot open port " + port + ": " + e.getMessage());
            System.err.println("Is another server already running on that port?");
            return;
        }

        // 4. Console of the administrator
        System.out.println("Type 'help' to see the commands.");
        commandLoop();
    }

    /** Reads and runs commands until "stop" succeeds */
    private void commandLoop() {
        while (true) {
            String line = readLine("tictrack> ");
            if (line == null) {
                // No console input (for example, the standard input was closed): the server keeps running
                ServerLog.info("No console input available. The server keeps running; stop the process to close it.");
                return;
            }
            String[] words = line.trim().split("\\s+");
            String command = words[0].toLowerCase();
            switch (command) {
                case "" -> { /* empty line: nothing to do */ }
                case "help" -> printHelp();
                case "status" -> printStatus();
                case "doctors" -> printDoctors();
                case "approve" -> approveDoctor(words);
                case "add-demo-doctors" -> addDemoDoctors();
                case "stop" -> {
                    if (stopServer()) {
                        return;
                    }
                }
                default -> System.out.println("Unknown command '" + command + "'. Type 'help'.");
            }
        }
    }

    private void printHelp() {
        System.out.println("""
                Commands:
                  status            port and connected clients (and which patient or doctor is logged in)
                  doctors           list of doctors and their account status
                  approve <id>      approve a doctor account that is PENDING_APPROVAL
                  add-demo-doctors  create two approved test doctors (password %s)
                  stop              stop the server (asks for the administrator password)
                  help              this list""".formatted(DEMO_DOCTOR_PASSWORD));
    }

    private void printStatus() {
        List<ClientHandler> clients = server.getActiveClients();
        System.out.println("Server " + (server.isRunning() ? "running" : "stopped") + " on port "
                + server.getPortNumber() + " (TLS 1.3). Connected clients: " + clients.size());
        for (ClientHandler client : clients) {
            Integer patientID = client.getLoggedInPatientID();
            Integer doctorID = client.getLoggedInDoctorID(); // the doctor application uses the same server
            String user = (patientID != null) ? "patient " + patientID
                    : (doctorID != null) ? "doctor " + doctorID : "not logged in";
            System.out.println("  " + client.getClientName() + "  " + client.getRemoteAddress() + "  " + user);
        }
    }

    private void printDoctors() {
        try {
            List<Doctor> doctors = database.getDoctorManager().getListOfDoctors();
            if (doctors.isEmpty()) {
                System.out.println("There are no doctors yet. Use 'add-demo-doctors' to create two for testing.");
            }
            for (Doctor doctor : doctors) {
                System.out.println("  " + doctor.getDoctorID() + "  " + doctor.getName() + " " + doctor.getSurname()
                        + "  " + doctor.getDoctorSpecialty() + "  " + doctor.getStatus());
            }
        } catch (StorageException e) {
            System.err.println("Cannot read the doctors: " + e.getMessage());
        }
    }

    private void approveDoctor(String[] words) {
        if (words.length != 2) {
            System.out.println("Use: approve <doctor id>   (see the IDs with 'doctors')");
            return;
        }
        try {
            int doctorID = Integer.parseInt(words[1]);
            boolean approved = database.getDoctorManager().updateAccountStatusOfDoctor(doctorID);
            System.out.println(approved ? "Doctor " + doctorID + " approved." : "There is no doctor " + doctorID + " waiting for approval.");
        } catch (NumberFormatException e) {
            System.out.println("The doctor id must be a number.");
        } catch (StorageException e) {
            System.err.println("Cannot approve the doctor: " + e.getMessage());
        }
    }

    /**
     * Creates two approved doctors so that the patient application can test GET_DOCTORS and CHOOSE_DOCTOR before
     * the doctor application exists. Running it twice does not duplicate them.
     */
    private void addDemoDoctors() {
        createDemoDoctor("dr.garcia", "Laura", "Garcia", "laura.garcia@tictrack.demo", DoctorSpecialty.NEUROLOGY, Gender.FEMALE);
        createDemoDoctor("dr.martin", "Pablo", "Martin", "pablo.martin@tictrack.demo", DoctorSpecialty.PSYCHIATRY, Gender.MALE);
    }

    private void createDemoDoctor(String username, String name, String surname, String email,
                                  DoctorSpecialty specialty, Gender gender) {
        try {
            if (database.getUserManager().getUserByUsername(username) != null) {
                System.out.println("  " + username + " already exists.");
                return;
            }
            int userID = authenticationService.registerUser(new User(username, DEMO_DOCTOR_PASSWORD, Role.DOCTOR));
            database.getDoctorManager().insertDoctor(new Doctor(userID, name, surname, email, specialty, gender,
                    AccountStatus.APPROVED));
            System.out.println("  Doctor " + userID + " created: " + name + " " + surname + " (username " + username + ")");
        } catch (StorageException | IllegalArgumentException | IllegalStateException e) {
            System.err.println("  Cannot create " + username + ": " + e.getMessage());
        }
    }

    /**
     * Stops the server: asks for the administrator password and, if patients are connected, for a confirmation.
     *
     * @return true if the server was stopped
     */
    private boolean stopServer() {
        String password = readPassword("Administrator password: ");
        if (password == null || !isAdminPassword(password)) {
            System.out.println("Wrong password. The server keeps running.");
            return false;
        }

        int connected = server.getConnectedClientCount();
        if (connected > 0) {
            String answer = readLine("There are " + connected + " connected client(s); they will be disconnected. Stop anyway? (yes/no): ");
            if (answer == null || !answer.trim().equalsIgnoreCase("yes")) {
                System.out.println("Stop cancelled. The server keeps running.");
                return false;
            }
        }

        try {
            server.stop(true); // true: the administrator confirmed, so connected clients are closed
            System.out.println("Server stopped. Bye!");
            return true;
        } catch (IOException e) {
            System.err.println("Error while stopping the server: " + e.getMessage());
            return false;
        }
    }

    /** The password is checked against the PBKDF2 hash of the ADMIN user stored in the database */
    private boolean isAdminPassword(String password) {
        try {
            User admin = database.getUserManager().getUserByUsernameAndPassword(ADMIN_USERNAME, password);
            return admin != null && admin.getRole() == Role.ADMIN;
        } catch (StorageException e) {
            System.err.println("Cannot check the password: " + e.getMessage());
            return false;
        }
    }

    /**
     * The first time the server starts there is no administrator: we ask for a password (twice) and store it
     * hashed with salt, like any other password.
     *
     * @return true if the administrator account exists (or was just created)
     */
    private boolean ensureAdminAccount() {
        try {
            if (database.getUserManager().getUserByUsername(ADMIN_USERNAME) != null) {
                return true;
            }
        } catch (StorageException e) {
            System.err.println("Cannot read the users: " + e.getMessage());
            return false;
        }

        System.out.println("First start: there is no administrator account yet.");
        System.out.println("Choose the administrator password (at least 8 characters). You will need it to stop the server.");
        for (int attempt = 1; attempt <= 3; attempt++) {
            String password = readPassword("New administrator password: ");
            String repeated = readPassword("Repeat the password: ");
            if (password == null || repeated == null) {
                return false; // no console input
            }
            if (!password.equals(repeated)) {
                System.out.println("The passwords are different. Try again.");
                continue;
            }
            try {
                InputValidator.checkPassword("password", password);
                authenticationService.registerUser(new User(ADMIN_USERNAME, password, Role.ADMIN));
                System.out.println("Administrator account created (username: " + ADMIN_USERNAME + ").");
                return true;
            } catch (InvalidInputException e) {
                System.out.println(e.getMessage());
            } catch (IllegalArgumentException | IllegalStateException e) {
                System.err.println("Cannot create the administrator: " + e.getMessage());
                return false;
            }
        }
        return false;
    }

    /** Reads one line typed by the administrator, or null if there is no more input */
    private String readLine(String prompt) {
        Console console = System.console();
        if (console != null) {
            return console.readLine(prompt);
        }
        System.out.print(prompt);
        System.out.flush();
        try {
            return keyboard.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Reads a password. In a real terminal it is hidden; the Run window of IntelliJ is not a real terminal,
     * so there it can be seen while typing.
     */
    private String readPassword(String prompt) {
        Console console = System.console();
        if (console != null) {
            char[] password = console.readPassword(prompt);
            return password == null ? null : new String(password);
        }
        return readLine(prompt);
    }
}