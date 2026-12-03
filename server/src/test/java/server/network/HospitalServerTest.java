package server.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import server.service.DoctorService;
import server.service.PatientService;
import server.service.SignalFileGenerator;
import server.infrastructure.network.HospitalServer;
import server.infrastructure.protocol.ServerProtocol;
import server.infrastructure.serverJDBC.ConnectionManagerJDBC;
import server.infrastructure.serverJDBC.SignsAndSymptomsManagerJDBC;
import server.service.AuthenticationService;
import server.service.MonitoringService;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end tests of the hospital server: a real HospitalServer with TLS 1.3, a temporary SQLite database and a
 * temporary recordings folder, and test clients that send the same JSON lines as the patient application.
 * Every test starts a new server on a free port (port 0) and deletes everything at the end.
 */
class HospitalServerTest {

    private static final String TLS_PASSWORD = "TicTrackTLS2026";
    private static final int TIMEOUT_MS = 10000;

    private Path workFolder;
    private Path recordingsFolder;
    private ConnectionManagerJDBC database;
    private MonitoringService monitoringService;
    private SignsAndSymptomsManagerJDBC signsAndSymptomsManager;
    private HospitalServer server;
    private int testDoctorID; // approved doctor that the test patients choose before sending data


    @BeforeEach
    void startServer() throws Exception {
        workFolder = Files.createTempDirectory("tictrack-server-test");
        recordingsFolder = workFolder.resolve("recordings");
        database = new ConnectionManagerJDBC(workFolder.resolve("test.db"));
        AuthenticationService authenticationService = new AuthenticationService(database.getUserManager(),
                database.getDoctorManager(), database.getPatientManager());

        PatientService patientService = new PatientService(database.getDoctorManager(), database.getPatientManager());
        DoctorService doctorService = new DoctorService(database.getDoctorManager(), database.getPatientManager(),
                database.getSignManager(), database.getSessionManager());
        SignalFileGenerator signalFileGenerator = new SignalFileGenerator(recordingsFolder);
        MonitoringService monitoringService = new MonitoringService(database.getSessionManager(), database.getSignManager(),
                database.getPatientManager(), signalFileGenerator);
        ServerProtocol serverProtocol = new ServerProtocol();

        server = new HospitalServer(0, serverProtocol, authenticationService, patientService, doctorService,
                monitoringService);

        server.start();

        //a patient must choose a doctor before sending questionnaires and recordings
        try (TestClient doctor = new TestClient()) {
            JsonObject registration = doctor.request(ServerProtocol.DOCTOR_REGISTRATION, newDoctor("dr.test"));
            assertEquals("OK", registration.get("status").getAsString(), registration.toString());
            testDoctorID = registration.getAsJsonObject("data").get("doctorID").getAsInt();
        }
        assertTrue(database.getDoctorManager().updateAccountStatusOfDoctor(testDoctorID)); // what the administrator does
    }

    @AfterEach
    void stopServerAndDeleteFiles() throws Exception {
        server.stop(true);
        Thread.sleep(200); // let the client threads finish
        try (Stream<Path> paths = Files.walk(workFolder)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    void registrationAndLoginWorkOverTls() throws Exception {
        try (TestClient client = new TestClient()) {
            int patientID = registerAndLogin(client, "ana.garcia");

            JsonObject login = client.request(ServerProtocol.LOGIN, credentials("ana.garcia"));
            assertEquals("OK", login.get("status").getAsString());
            JsonObject patient = login.getAsJsonObject("data");
            assertEquals(patientID, patient.get("patientID").getAsInt());
            assertEquals(-1, patient.get("assignedDoctorID").getAsInt(), "No doctor must travel as -1, never 0");
            assertEquals("2004-03-15", patient.get("dateOfBirth").getAsString());
            assertTrue(patient.get("monitoringSessionList").isJsonArray());

            // The patient application rejects any field that is not one of these five
            assertTrue(Set.of("type", "action", "status", "data", "info").containsAll(login.keySet()));
        }
    }

    @Test
    void wrongPasswordAndDuplicatedUsernameGetAnError() throws Exception {
        try (TestClient client = new TestClient()) {
            registerAndLogin(client, "ana.garcia");

            JsonObject wrongPassword = credentials("ana.garcia");
            wrongPassword.addProperty("password", "wrong-password");
            JsonObject login = client.request(ServerProtocol.LOGIN, wrongPassword);
            assertEquals("ERROR", login.get("status").getAsString());
            assertEquals("Wrong username or password", login.get("info").getAsString());

            JsonObject again = client.request(ServerProtocol.USER_REGISTRATION, newUser("ana.garcia"));
            assertEquals("ERROR", again.get("status").getAsString());
        }
    }

    @Test
    void unfinishedRegistrationDoesNotBlockTheUsername() throws Exception {
        // Step 1 only, and then the patient closes the application
        try (TestClient client = new TestClient()) {
            JsonObject registration = client.request(ServerProtocol.USER_REGISTRATION, newUser("lola"));
            assertEquals("OK", registration.get("status").getAsString(), registration.toString());
        }
        waitUntil(() -> server.getConnectedClientCount() == 0);
        Thread.sleep(200);

        try (TestClient client = new TestClient()) {
            assertEquals("OK", client.request(ServerProtocol.USER_REGISTRATION, newUser("lola")).get("status").getAsString(),
                    "The account of the unfinished registration must have been deleted when the connection closed");
            // The patient goes back from step 2 and does step 1 again on the same connection
            assertEquals("OK", client.request(ServerProtocol.USER_REGISTRATION, newUser("lola")).get("status").getAsString(),
                    "Doing step 1 again must not block the username");
            registerAndLogin(client, "ana.garcia"); // a finished registration
        }
        waitUntil(() -> server.getConnectedClientCount() == 0);
        Thread.sleep(200);

        try (TestClient client = new TestClient()) {
            JsonObject login = client.request(ServerProtocol.LOGIN, credentials("ana.garcia"));
            assertEquals("OK", login.get("status").getAsString(), "A finished registration is never deleted");
        }
    }

    @Test
    void questionnairesAndRecordingsNeedAChosenDoctor() throws Exception {
        try (TestClient client = new TestClient()) {
            int patientID = registerAndLogin(client, "ana.garcia"); // a new patient has no doctor yet
            JsonObject questionnaire = new JsonObject();
            questionnaire.addProperty("patientID", patientID);
            questionnaire.addProperty("hasMotorTics", true);
            questionnaire.addProperty("hasVocalTics", false);
            questionnaire.addProperty("ticSeverityLevel", 4);
            questionnaire.addProperty("hasMuscleTension", true);
            questionnaire.addProperty("hasPremonitoryUrge", true);
            questionnaire.addProperty("stressLevel", 3);
            questionnaire.addProperty("fatigueLevel", 2);
            questionnaire.addProperty("dailyLifeInterferenceLevel", 5);

            JsonObject withoutDoctor = client.request(ServerProtocol.SUBMIT_SIGNS_AND_SYMPTOMS, questionnaire);
            assertEquals("ERROR", withoutDoctor.get("status").getAsString());
            assertTrue(withoutDoctor.get("info").getAsString().contains("choose your doctor"), withoutDoctor.toString());

            chooseTheTestDoctor(client, patientID);
            JsonObject withDoctor = client.request(ServerProtocol.SUBMIT_SIGNS_AND_SYMPTOMS, questionnaire);
            assertEquals("OK", withDoctor.get("status").getAsString(), withDoctor.toString());
        }
    }

    @Test
    void actionsBeforeLoginAreRejected() throws Exception {
        try (TestClient client = new TestClient()) {
            JsonObject response = client.request(ServerProtocol.GET_DOCTORS, new JsonObject());
            assertEquals("ERROR", response.get("status").getAsString());
            assertEquals("Please log in first", response.get("info").getAsString());
        }
    }

    @Test
    void fullRecordingIsSavedInOneCsvFileWithItsDescription() throws Exception {
        try (TestClient client = new TestClient()) {
            int patientID = registerAndLogin(client, "ana.garcia");
            int sessionID = createSession(client, patientID, "ECG");

            for (int blockIndex = 0; blockIndex < ServerProtocol.TOTAL_BLOCKS; blockIndex++) {
                JsonObject response = client.request(ServerProtocol.SUBMIT_MONITORING, block(sessionID, 1, blockIndex));
                assertEquals("OK", response.get("status").getAsString(), "block " + blockIndex);
            }

            Path csv = recordingsFolder.resolve("Garcia Fandino_Ana_2026-11-29_10-15-30_ECG_session" + sessionID + ".csv");
            assertTrue(Files.exists(csv), "The file name must contain the patient, the date and time, the signal and the session");
            List<String> lines = Files.readAllLines(csv);
            // The description lines say whose signal it is and when it was recorded
            assertEquals("# TicTrack physiological signal recording", lines.get(0));
            assertTrue(lines.contains("# Patient ID: " + patientID), "The file must contain the patient ID");
            assertTrue(lines.contains("# Monitoring session ID: " + sessionID), "The file must contain the session ID");
            int headerLine = lines.indexOf("sample,time_s,ECG");
            assertTrue(headerLine > 0, "The description lines, then the CSV header");
            assertEquals(headerLine + 1 + ServerProtocol.TOTAL_FRAMES, lines.size(), "header + 60000 samples");
            assertEquals("250,2.5,250", lines.get(headerLine + 1 + 250));

            assertEquals("COMPLETED_MONITORING", sessionState(sessionID));
            assertEquals(csv.getFileName().toString(), sessionColumn(sessionID, "recording_file"),
                    "The monitoring session must keep the name of its file");
        }
    }

    @Test
    void bothSignalsAreSentInOneRecordingAndSavedInOneFile() throws Exception {
        try (TestClient client = new TestClient()) {
            int patientID = registerAndLogin(client, "ana.garcia");
            int sessionID = createSession(client, patientID, "BOTH");

            // The patient app sends ONE recording with the two channels: [0, 1] = [EMG, ECG]
            for (int blockIndex = 0; blockIndex < ServerProtocol.TOTAL_BLOCKS; blockIndex++) {
                assertEquals("OK", client.request(ServerProtocol.SUBMIT_MONITORING, blockOfBothChannels(sessionID, blockIndex))
                        .get("status").getAsString(), "block " + blockIndex);
            }
            assertEquals("COMPLETED_MONITORING", sessionState(sessionID));
            String recordingFile = sessionColumn(sessionID, "recording_file");

            assertEquals("Garcia Fandino_Ana_2026-11-29_10-15-30_BOTH_session" + sessionID + ".csv", recordingFile);
            List<String> lines = Files.readAllLines(recordingsFolder.resolve(recordingFile));
            assertTrue(lines.contains("sample,time_s,EMG,ECG"), "One column for each signal");
        }
    }

    @Test
    void blocksInTheWrongOrderOrWithWrongValuesGetAnErrorWithTheirIndex() throws Exception {
        try (TestClient client = new TestClient()) {
            int patientID = registerAndLogin(client, "ana.garcia");
            int sessionID = createSession(client, patientID, "ECG");

            assertEquals("OK", client.request(ServerProtocol.SUBMIT_MONITORING, block(sessionID, 1, 0)).get("status").getAsString());

            JsonObject skipped = client.request(ServerProtocol.SUBMIT_MONITORING, block(sessionID, 1, 2));
            assertEquals("ERROR", skipped.get("status").getAsString());
            assertEquals(2, skipped.getAsJsonObject("data").get("blockIndex").getAsInt());

            JsonObject wrongChannel = client.request(ServerProtocol.SUBMIT_MONITORING, block(sessionID, 0, 1));
            assertEquals("ERROR", wrongChannel.get("status").getAsString(), "EMG blocks cannot go to an ECG session");

            JsonObject tooBig = block(sessionID, 1, 1);
            tooBig.getAsJsonArray("frames").get(0).getAsJsonArray().set(0, new com.google.gson.JsonPrimitive(5000));
            assertEquals("ERROR", client.request(ServerProtocol.SUBMIT_MONITORING, tooBig).get("status").getAsString());

            assertEquals("OK", client.request(ServerProtocol.SUBMIT_MONITORING, block(sessionID, 1, 1)).get("status").getAsString(),
                    "After the errors the right block is still accepted");
        }
    }

    @Test
    void patientCannotReadOrWriteTheDataOfAnotherPatient() throws Exception {
        try (TestClient ana = new TestClient(); TestClient luis = new TestClient()) {
            int anaID = registerAndLogin(ana, "ana.garcia");
            int anaSession = createSession(ana, anaID, "ECG");
            registerAndLogin(luis, "luis.lopez");

            JsonObject spy = new JsonObject();
            spy.addProperty("patientID", anaID);
            JsonObject response = luis.request(ServerProtocol.GET_MONITORING_SESSIONS, spy);
            assertEquals("ERROR", response.get("status").getAsString());
            assertEquals("You can only send or read your own data", response.get("info").getAsString());

            JsonObject stolenBlock = luis.request(ServerProtocol.SUBMIT_MONITORING, block(anaSession, 1, 0));
            assertEquals("ERROR", stolenBlock.get("status").getAsString());
        }
    }

    @Test
    void wrongMessagesGetAnErrorAndTheConnectionStaysOpen() throws Exception {
        try (TestClient client = new TestClient()) {
            JsonObject garbage = client.raw("this is not json");
            assertEquals("ERROR", garbage.get("status").getAsString());
            assertEquals(ServerProtocol.UNKNOWN_ACTION, garbage.get("action").getAsString());

            JsonObject unknown = client.raw("{\"type\":\"REQUEST\",\"action\":\"DELETE_ALL\",\"data\":{}}");
            assertEquals(ServerProtocol.UNKNOWN_ACTION, unknown.get("action").getAsString(), "Unknown actions are answered as UNKNOWN");
            assertEquals("ERROR", unknown.get("status").getAsString());

            // The connection still works after the bad messages
            registerAndLogin(client, "ana.garcia");
        }
    }

    @Test
    void disconnectionDuringARecordingCancelsIt() throws Exception {
        int sessionID;
        try (TestClient client = new TestClient()) {
            int patientID = registerAndLogin(client, "ana.garcia");
            sessionID = createSession(client, patientID, "EMG");
            for (int blockIndex = 0; blockIndex < 10; blockIndex++) {
                client.request(ServerProtocol.SUBMIT_MONITORING, block(sessionID, 0, blockIndex));
            }
        } // the client closes the connection in the middle of the recording

        waitUntil(() -> server.getConnectedClientCount() == 0);
        Thread.sleep(200);
        assertEquals("FAILED_MONITORING", sessionState(sessionID));
        try (Stream<Path> files = Files.list(recordingsFolder)) {
            assertEquals(0, files.count(), "The incomplete .part file must be deleted");
        }
    }

    @Test
    void twoPatientsCanSendRecordingsAtTheSameTime() throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread[] patients = new Thread[2];
        for (int p = 0; p < patients.length; p++) {
            final String username = "parallel" + p;
            patients[p] = new Thread(() -> {
                try (TestClient client = new TestClient()) {
                    int patientID = registerAndLogin(client, username);
                    int sessionID = createSession(client, patientID, "ECG");
                    for (int blockIndex = 0; blockIndex < ServerProtocol.TOTAL_BLOCKS; blockIndex++) {
                        JsonObject response = client.request(ServerProtocol.SUBMIT_MONITORING, block(sessionID, 1, blockIndex));
                        if (!"OK".equals(response.get("status").getAsString())) {
                            throw new AssertionError(username + " block " + blockIndex + ": " + response);
                        }
                    }
                } catch (Throwable t) {
                    error.set(t);
                }
            });
            patients[p].start();
        }
        for (Thread patient : patients) {
            patient.join(60000);
        }
        assertNull(error.get(), "A parallel patient failed: " + error.get());
        try (Stream<Path> files = Files.list(recordingsFolder)) {
            assertEquals(2, files.filter(file -> file.toString().endsWith(".csv")).count());
        }
    }

    @Test
    void serverDoesNotStopWithConnectedClientsUnlessItIsForced() throws Exception {
        try (TestClient client = new TestClient()) {
            client.request(ServerProtocol.GET_DOCTORS, new JsonObject()); // makes sure the client is connected
            assertEquals(1, server.getConnectedClientCount());

            assertThrows(IllegalStateException.class, () -> server.stop(false));
            assertTrue(server.isRunning());

            server.stop(true);
            assertFalse(server.isRunning());
            assertThrows(IOException.class, () -> client.request(ServerProtocol.GET_DOCTORS, new JsonObject()),
                    "The client connection must be closed by the forced stop");
        }
    }

    // Helpers: they build the same JSON as PatientProtocol

    private int registerAndLogin(TestClient client, String username) throws IOException {
        JsonObject registration = client.request(ServerProtocol.USER_REGISTRATION, newUser(username));
        assertEquals("OK", registration.get("status").getAsString(), registration.toString());
        int userID = registration.getAsJsonObject("data").get("userID").getAsInt();

        JsonObject patient = new JsonObject();
        patient.addProperty("patientID", userID);
        patient.addProperty("assignedDoctorID", -1);
        patient.addProperty("name", "Ana");
        patient.addProperty("surname", "Garcia Fandino");
        patient.addProperty("email", username + "@example.com");
        patient.addProperty("dateOfBirth", "2004-03-15");
        patient.addProperty("phoneNumber", "600123456");
        patient.addProperty("gender", "FEMALE");
        patient.add("monitoringSessionList", new JsonArray());
        JsonObject clientRegistration = client.request(ServerProtocol.CLIENT_REGISTRATION, patient);
        assertEquals("OK", clientRegistration.get("status").getAsString(), clientRegistration.toString());

        JsonObject login = client.request(ServerProtocol.LOGIN, credentials(username));
        assertEquals("OK", login.get("status").getAsString(), login.toString());
        return login.getAsJsonObject("data").get("patientID").getAsInt();
    }

    private int createSession(TestClient client, int patientID, String signal) throws IOException {
        chooseTheTestDoctor(client, patientID);
        JsonObject questionnaire = new JsonObject();
        questionnaire.addProperty("patientID", patientID);
        questionnaire.addProperty("hasMotorTics", true);
        questionnaire.addProperty("hasVocalTics", false);
        questionnaire.addProperty("ticSeverityLevel", 4);
        questionnaire.addProperty("hasMuscleTension", true);
        questionnaire.addProperty("hasPremonitoryUrge", true);
        questionnaire.addProperty("stressLevel", 3);
        questionnaire.addProperty("fatigueLevel", 2);
        questionnaire.addProperty("dailyLifeInterferenceLevel", 5);
        JsonObject questionnaireResponse = client.request(ServerProtocol.SUBMIT_SIGNS_AND_SYMPTOMS, questionnaire);
        int questionnaireID = questionnaireResponse.getAsJsonObject("data").get("signsAndSymptomsID").getAsInt();

        JsonObject session = new JsonObject();
        session.addProperty("patientID", patientID);
        session.addProperty("signsAndSymptomsID", questionnaireID);
        session.addProperty("startTime", "2026-11-29T10:15:30");
        session.addProperty("endTime", "2026-11-29T10:25:30");
        session.addProperty("monitoringState", "PENDING_SUBMISSION");
        session.addProperty("signalMeasured", signal);
        JsonObject sessionResponse = client.request(ServerProtocol.SUBMIT_MONITORING_SESSION, session);
        assertEquals("OK", sessionResponse.get("status").getAsString(), sessionResponse.toString());
        return sessionResponse.getAsJsonObject("data").get("monitoringSessionID").getAsInt();
    }

    private void chooseTheTestDoctor(TestClient client, int patientID) throws IOException {
        JsonObject choice = new JsonObject();
        choice.addProperty("patientID", patientID);
        choice.addProperty("doctorID", testDoctorID);
        JsonObject response = client.request(ServerProtocol.CHOOSE_DOCTOR, choice);
        assertEquals("OK", response.get("status").getAsString(), response.toString());
    }

    private static JsonObject newDoctor(String username) {
        JsonObject doctor = credentials(username);
        doctor.addProperty("name", "Laura");
        doctor.addProperty("surname", "Perez");
        doctor.addProperty("email", username + "@hospital.com");
        doctor.addProperty("doctorSpecialty", "NEUROLOGY");
        doctor.addProperty("gender", "FEMALE");
        return doctor;
    }

    /** One block of 1000 frames of one channel; the value of sample n is n % 1024 */
    private static JsonObject block(int sessionID, int channel, int blockIndex) {
        JsonObject data = new JsonObject();
        data.addProperty("monitoringSessionID", sessionID);
        data.addProperty("samplingFrequency", ServerProtocol.SAMPLING_FREQUENCY);
        JsonArray channels = new JsonArray();
        channels.add(channel);
        data.add("channelsToAcquire", channels);
        data.addProperty("blockIndex", blockIndex);
        data.addProperty("totalBlocks", ServerProtocol.TOTAL_BLOCKS);
        JsonArray frames = new JsonArray();
        for (int i = 0; i < ServerProtocol.FRAMES_PER_BLOCK; i++) {
            JsonArray frame = new JsonArray();
            frame.add((blockIndex * ServerProtocol.FRAMES_PER_BLOCK + i) % 1024);
            frames.add(frame);
        }
        data.add("frames", frames);
        return data;
    }

    /** One block of 1000 frames with the two channels [EMG, ECG]; the ECG value is 100 higher than the EMG value */
    private static JsonObject blockOfBothChannels(int sessionID, int blockIndex) {
        JsonObject data = new JsonObject();
        data.addProperty("monitoringSessionID", sessionID);
        data.addProperty("samplingFrequency", ServerProtocol.SAMPLING_FREQUENCY);
        JsonArray channels = new JsonArray();
        channels.add(ServerProtocol.EMG_CHANNEL);
        channels.add(ServerProtocol.ECG_CHANNEL);
        data.add("channelsToAcquire", channels);
        data.addProperty("blockIndex", blockIndex);
        data.addProperty("totalBlocks", ServerProtocol.TOTAL_BLOCKS);
        JsonArray frames = new JsonArray();
        for (int i = 0; i < ServerProtocol.FRAMES_PER_BLOCK; i++) {
            int sample = blockIndex * ServerProtocol.FRAMES_PER_BLOCK + i;
            JsonArray frame = new JsonArray();
            frame.add(sample % 1024);
            frame.add((sample + 100) % 1024);
            frames.add(frame);
        }
        data.add("frames", frames);
        return data;
    }

    private static JsonObject newUser(String username) {
        JsonObject user = credentials(username);
        user.addProperty("role", "PATIENT");
        return user;
    }

    private static JsonObject credentials(String username) {
        JsonObject data = new JsonObject();
        data.addProperty("username", username);
        data.addProperty("password", "Tics2026!");
        return data;
    }

    private String sessionState(int sessionID) throws Exception {
        return sessionColumn(sessionID, "state");
    }

    /** Reads one column of a monitoring session directly from the database (the column name is written by the test) */
    private String sessionColumn(int sessionID, String column) throws Exception {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT " + column + " FROM monitoring_sessions WHERE monitoring_session_id = ?")) {
            statement.setInt(1, sessionID);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getString(1);
            }
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + TIMEOUT_MS;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) {
            Thread.sleep(50);
        }
    }

    /** A test client that talks to the server like PatientServerConnection: TLS 1.3, one JSON object per line */
    private class TestClient implements AutoCloseable {
        private final SSLSocket socket;
        private final BufferedReader reader;
        private final BufferedWriter writer;

        TestClient() throws Exception {
            KeyStore trustStore = KeyStore.getInstance("PKCS12");
            try (InputStream in = HospitalServerTest.class.getResourceAsStream("/tls/client-truststore.p12")) {
                assertNotNull(in, "Missing test resource /tls/client-truststore.p12");
                trustStore.load(in, TLS_PASSWORD.toCharArray());
            }
            TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trustStore);
            SSLContext context = SSLContext.getInstance("TLSv1.3");
            context.init(null, trustManagers.getTrustManagers(), null);

            socket = (SSLSocket) context.getSocketFactory().createSocket("localhost", server.getPortNumber());
            socket.setEnabledProtocols(new String[]{"TLSv1.3"});
            socket.setSoTimeout(TIMEOUT_MS);
            socket.startHandshake();
            reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        JsonObject request(String action, JsonObject data) throws IOException {
            JsonObject request = new JsonObject();
            request.addProperty("type", ServerProtocol.REQUEST);
            request.addProperty("action", action);
            request.add("data", data);
            return raw(request.toString());
        }

        JsonObject raw(String line) throws IOException {
            writer.write(line);
            writer.write('\n');
            writer.flush();
            String response = reader.readLine();
            if (response == null) {
                throw new IOException("The server closed the connection");
            }
            return JsonParser.parseString(response).getAsJsonObject();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
