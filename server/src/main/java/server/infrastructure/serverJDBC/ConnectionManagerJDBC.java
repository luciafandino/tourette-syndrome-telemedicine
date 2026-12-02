package server.infrastructure.serverJDBC;

import server.exceptions.StorageException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.ResultSet;


public class ConnectionManagerJDBC {

    private final String url;

    private UserManagerJDBC userMan;
    private PatientManagerJDBC patientMan;
    private DoctorManagerJDBC doctorMan;
    private MonitoringSessionManagerJDBC sessionMan;
    private SignsAndSymptomsManagerJDBC signMan;

    /** Default constructor placing the DB inside the server module */
    public ConnectionManagerJDBC() throws StorageException {
        this(Path.of("server", "src", "main", "resources", "TicTrackDB.db"));
    }

    /** Custom path constructor (useful for JUnit tests with temporary folders) */
    public ConnectionManagerJDBC(Path dbFile) throws StorageException {
        try {
            Path folder = dbFile.toAbsolutePath().getParent();
            if (folder != null) {
                Files.createDirectories(folder);
            }
        } catch (IOException e) {
            throw new StorageException("Cannot create database directory: " + dbFile, e);
        }

        this.url = "jdbc:sqlite:" + dbFile.toAbsolutePath();
        createTables();
        initManagers();
    }

    /**
     * Opens a short-lived, thread-safe connection with foreign keys and WAL mode enabled.
     * Callers must close it using try-with-resources.
     */
    public Connection getConnection() throws SQLException {
        // Short-lived connections per operation: better for a server that handles multiple clients simultaneously
        // In this way, each thread has a guaranteed safe connection to the database
        Connection connection = DriverManager.getConnection(url);
        try (Statement statement = connection.createStatement()) {
            // We tell SWL explicitly to enforce foreign key constraints (i.e. having a reliable protocol of data modification/removal/addition within tables of the db)
            // This is necessary because our db relies heavily on relationships between tables --> we want to guarantee data integrity
            statement.execute("PRAGMA foreign_keys = ON");
            /* The WAL line switches SQLite's transaction journal from the default rollback mode to Write-Ahead Logging (WAL)
               Default mode --> when a write operation happens, it locks the entire db.
               WAL mode --> allows readers and writers to work concurrently.
               i.e. we need to set the WAL mode for handling properly multiple simultaneous connections
            */
            statement.execute("PRAGMA journal_mode = WAL");
            /*
            The following line of code tells SQLite to wait up to 30 seconds (30k milliseconds) if another thread is currently writing to the db,
            instead of immediately throwing an exception.
             */
            statement.execute("PRAGMA busy_timeout = 30000");
        }
        return connection;
    }

    /**
     * Method that creates the tables of the DB is they do not already exist.
     * This method creates the 5 tables with their respective fields.
     * @throws StorageException exception thrown when an underlying issue when executing the SQL DDL (Data
     * Definition Language) statements (used to build, modify, and manage the structure of the DB objects)
     * or when a there was a failure during the transaction commit/rollback lifecycle.
     */
    private void createTables() throws StorageException {
        // The tables will only be created only if they do not exist already
        String[] tableStatements = {
                // Users Table
                """
            CREATE TABLE IF NOT EXISTS users (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT NOT NULL UNIQUE,
                password_hash TEXT NOT NULL,
                salt TEXT NOT NULL,
                role TEXT NOT NULL CHECK (role IN ('ADMIN', 'DOCTOR', 'PATIENT'))
           );
            """,
                // Doctors Table
                // comes before Patients table due to the foreign key
                """
            CREATE TABLE IF NOT EXISTS doctors (
                user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
                name TEXT NOT NULL,
                surname TEXT NOT NULL,
                email TEXT NOT NULL,
                specialty TEXT NOT NULL,
                gender TEXT NOT NULL,
                account_status TEXT NOT NULL CHECK (account_status IN ('PENDING_APPROVAL', 'APPROVED'))
            );
            """,
                // Patients Table
                """
            CREATE TABLE IF NOT EXISTS patients (
                user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
                name TEXT NOT NULL,
                surname TEXT NOT NULL,
                gender TEXT NOT NULL,
                email TEXT NOT NULL,
                phone TEXT NOT NULL,
                date_of_birth TEXT,
                assigned_doctor_id INTEGER REFERENCES doctors(user_id) ON DELETE SET NULL
            );
            """,
                // Signs and Symptoms Table
                """
            CREATE TABLE IF NOT EXISTS signs_and_symptoms (
                symptom_id INTEGER PRIMARY KEY AUTOINCREMENT,
                patient_id INTEGER NOT NULL REFERENCES patients(user_id) ON DELETE CASCADE,
                has_motor_tics INTEGER NOT NULL CHECK (has_motor_tics IN (0, 1)),
                has_vocal_tics INTEGER NOT NULL CHECK (has_vocal_tics IN (0, 1)),
                tic_severity_level INTEGER NOT NULL CHECK (tic_severity_level BETWEEN 1 AND 5),
                has_muscle_tension INTEGER NOT NULL CHECK (has_muscle_tension IN (0, 1)),
                has_premonitory_urge INTEGER NOT NULL CHECK (has_premonitory_urge IN (0, 1)),
                stress_level INTEGER NOT NULL CHECK (stress_level BETWEEN 1 AND 5),
                fatigue_level INTEGER NOT NULL CHECK (fatigue_level BETWEEN 1 AND 5),
                daily_life_interference_level INTEGER NOT NULL CHECK (daily_life_interference_level BETWEEN 1 AND 5),
                reported_at TEXT NOT NULL -- date and time when the server received the questionnaire (yyyy-MM-ddTHH:mm:ss)
            );
            """,
                // Monitoring Sessions Table
                """
            CREATE TABLE IF NOT EXISTS monitoring_sessions (
                -- Primary Key
                monitoring_session_id INTEGER PRIMARY KEY AUTOINCREMENT,
                
                patient_id INTEGER NOT NULL,
                signs_and_symptoms_id INTEGER NOT NULL UNIQUE, -- unique to enforce the 1 to 1 relationship
                start_time TEXT NOT NULL,
                end_time TEXT NOT NULL,
                state TEXT NOT NULL,
                signal_measured TEXT NOT NULL,
                ecg_file TEXT, -- name of the CSV file with the ECG signal (NULL until the server has received it)
                emg_file TEXT, -- name of the CSV file with the EMG signal (NULL until the server has received it)
                doctor_feedback TEXT, -- comment of the doctor about this monitoring (NULL until the doctor writes one)
                feedback_time TEXT, -- date and time of the last change of the comment (yyyy-MM-ddTHH:mm:ss)
                       
                -- Foreign Key constraints linking to their respective parent tables
                FOREIGN KEY (patient_id) REFERENCES patients(user_id) ON DELETE CASCADE,
                FOREIGN KEY (signs_and_symptoms_id) REFERENCES signs_and_symptoms(symptom_id) ON DELETE CASCADE
            );
            """
        };

        try (Connection connection = getConnection()) {
            connection.setAutoCommit(false);
            try (Statement stmt = connection.createStatement()) {
                for (String sql : tableStatements) {
                    stmt.executeUpdate(sql);
                }
                // Databases created before have no signal file columns: we add them without losing any data
                addColumnIfMissing(connection, "monitoring_sessions", "ecg_file", "TEXT");
                addColumnIfMissing(connection, "monitoring_sessions", "emg_file", "TEXT");
                // The same for the comment of the doctor (columns added for the doctor application)
                // TODO CHECK IF WE LEAVE THESE 2 LINES OR NOT
                addColumnIfMissing(connection, "monitoring_sessions", "doctor_feedback", "TEXT");
                addColumnIfMissing(connection, "monitoring_sessions", "feedback_time", "TEXT");
                connection.commit();
                System.out.println("Database tables initialized at: " + url);
            } catch (SQLException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new StorageException("Cannot create the database tables", e);
        }
    }

    /**
     * Method that adds a column to a table that already exists, only if the column is not there yet.
     * "CREATE TABLE IF NOT EXISTS" never changes a table that already exists, so a database created before a new
     * column was added would not have it. SQLite can add a nullable column with ALTER TABLE without losing data.
     * The table and column names are written in our code (never received from a client), so they are safe in the SQL text.
     * @param connection open connection (inside the transaction of createTables).
     * @param table name of the table.
     * @param column name of the new column.
     * @param type SQL type of the new column, for example TEXT.
     * @throws SQLException if the table cannot be read or changed.
     */
    private void addColumnIfMissing(Connection connection, String table, String column, String type) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet columns = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (columns.next()) {
                if (column.equals(columns.getString("name"))) {
                    return; // the column already exists: nothing to do
                }
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        }
    }
    /**
     * Method that initialises the attributes of managers' instances calling their respective
     * constructors and passing the connectionManagerJDBC as parameter.
     */
    private void initManagers() {
        this.userMan = new UserManagerJDBC(this);
        this.patientMan = new PatientManagerJDBC(this);
        this.doctorMan = new DoctorManagerJDBC(this);
        this.sessionMan = new MonitoringSessionManagerJDBC(this);
        this.signMan = new SignsAndSymptomsManagerJDBC(this);
    }

    // Getters for the managers' objects
    public UserManagerJDBC getUserManager() { return userMan; }
    public PatientManagerJDBC getPatientManager() { return patientMan; }
    public DoctorManagerJDBC getDoctorManager() { return doctorMan; }
    public MonitoringSessionManagerJDBC getSessionManager() { return sessionMan; }
    public SignsAndSymptomsManagerJDBC getSignManager() { return signMan; }
}
