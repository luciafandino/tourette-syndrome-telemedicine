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
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end tests of the actions of the doctor application: a real HospitalServer with TLS 1.3, a temporary SQLite
 * database and a temporary recordings folder. The test clients send the same JSON lines as DoctorProtocol (doctor)
 * and PatientProtocol (patient).
 * <p>
 * Every test starts a new server on a free port (port 0) and deletes everything at the end.
 */
class DoctorActionsTest {

    private static final String TLS_PASSWORD = "TicTrackTLS2026";
    private static final String PASSWORD = "Tics2026!";
    private static final int TIMEOUT_MS = 10000;

    private Path workFolder;
    private ConnectionManagerJDBC database;
    private HospitalServer server;

    @BeforeEach
    void startServer() throws Exception {
        workFolder = Files.createTempDirectory("tictrack-doctor-test");
        database = new ConnectionManagerJDBC(workFolder.resolve("test.db"));
        AuthenticationService authenticationService = new AuthenticationService(database.getUserManager(),
                database.getDoctorManager(), database.getPatientManager());
        PatientService patientService = new PatientService(database.getDoctorManager(), database.getPatientManager());
        DoctorService doctorService = new DoctorService(database.getDoctorManager(), database.getPatientManager(),
                database.getSignManager(), database.getSessionManager());
        SignalFileGenerator signalFileGenerator = new SignalFileGenerator(workFolder.resolve("recordings"));
        MonitoringService monitoringService = new MonitoringService(database.getSessionManager(), database.getSignManager(),
                database.getPatientManager(), signalFileGenerator);
        ServerProtocol serverProtocol = new ServerProtocol();
        server = new HospitalServer(0, serverProtocol, authenticationService, patientService, doctorService,
                monitoringService);
        server.start();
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
    void newDoctorCanLogInOnlyAfterTheAdministratorApprovesTheAccount() throws Exception {
        try (TestClient doctor = new TestClient()) {
            JsonObject registration = doctor.request(ServerProtocol.DOCTOR_REGISTRATION, newDoctor("dr.perez"));
            assertEquals("OK", registration.get("status").getAsString(), registration.toString());
            int doctorID = registration.getAsJsonObject("data").get("doctorID").getAsInt();

            JsonObject waiting = doctor.request(ServerProtocol.DOCTOR_LOGIN, credentials("dr.perez"));
            assertEquals("ERROR", waiting.get("status").getAsString());
            assertEquals("Your account is waiting for the approval of the administrator", waiting.get("info").getAsString());

            // What the "Approve" button of the administrator window does
            assertTrue(database.getDoctorManager().updateAccountStatusOfDoctor(doctorID));

            JsonObject login = doctor.request(ServerProtocol.DOCTOR_LOGIN, credentials("dr.perez"));
            assertEquals("OK", login.get("status").getAsString(), login.toString());
            JsonObject data = login.getAsJsonObject("data");
            assertEquals(doctorID, data.get("doctorID").getAsInt());
            assertEquals("Juan", data.get("name").getAsString());
            assertEquals("NEUROLOGY", data.get("doctorSpecialty").getAsString());
            assertEquals("APPROVED", data.get("status").getAsString());
            assertTrue(Set.of("type", "action", "status", "data", "info").containsAll(login.keySet()));
        }
    }


    @Test
    void doctorActionsNeedADoctorLogin() throws Exception {
        try (TestClient client = new TestClient()) {
            assertError(client.request(ServerProtocol.GET_ASSIGNED_PATIENTS, new JsonObject()), "Please log in as a doctor first");

            // A patient session does not open the doctor actions
            int patientID = registerPatient(client, "ana.garcia", -1);
            assertError(client.request(ServerProtocol.GET_PATIENT_MONITORING_SESSIONS, patientData(patientID)),
                    "Please log in as a doctor first");

            // A doctor session does not open the patient actions
            approvedDoctor(client, "dr.perez");
            assertEquals("OK", client.request(ServerProtocol.DOCTOR_LOGIN, credentials("dr.perez")).get("status").getAsString());
            assertError(client.request(ServerProtocol.GET_DOCTORS, new JsonObject()), "Please log in first");
        }
    }

    @Test
    void doctorSeesThePatientsThatChoseHimWithTheirQuestionnairesSessionsAndSignals() throws Exception {
        try (TestClient patient = new TestClient(); TestClient doctor = new TestClient()) {
            int doctorID = approvedDoctor(doctor, "dr.perez");
            int patientID = registerPatient(patient, "ana.garcia", doctorID);
            int sessionID = createSession(patient, patientID, "ECG");
            sendRecording(patient, sessionID, ServerProtocol.ECG_CHANNEL);

            loginDoctor(doctor, "dr.perez");

            // 1. The list of patients
            JsonObject patients = doctor.request(ServerProtocol.GET_ASSIGNED_PATIENTS, new JsonObject());
            assertEquals("OK", patients.get("status").getAsString(), patients.toString());
            JsonArray patientList = patients.getAsJsonArray("data");
            assertEquals(1, patientList.size());
            assertEquals(patientID, patientList.get(0).getAsJsonObject().get("patientID").getAsInt());
            assertEquals(1, patientList.get(0).getAsJsonObject().getAsJsonArray("monitoringSessionList").size());

            // 2. The questionnaires, with the date when the server received them
            JsonObject questionnaires = doctor.request(ServerProtocol.GET_PATIENT_SIGNS_AND_SYMPTOMS, patientData(patientID));
            assertEquals("OK", questionnaires.get("status").getAsString(), questionnaires.toString());
            JsonObject questionnaire = questionnaires.getAsJsonArray("data").get(0).getAsJsonObject();
            assertEquals(4, questionnaire.get("ticSeverityLevel").getAsInt());
            assertTrue(questionnaire.get("reportedAt").getAsString().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}"));

            // 3. The monitoring sessions, saying which signals can be shown
            JsonObject sessions = doctor.request(ServerProtocol.GET_PATIENT_MONITORING_SESSIONS, patientData(patientID));
            JsonObject session = sessions.getAsJsonArray("data").get(0).getAsJsonObject();
            assertEquals(sessionID, session.get("monitoringSessionID").getAsInt());
            assertEquals("COMPLETED_MONITORING", session.get("monitoringState").getAsString());
            assertEquals("ECG", session.get("signalMeasured").getAsString(), "This session only measured the ECG");
            assertFalse(session.has("doctorFeedback"), "No comment yet: Gson leaves out null fields");

            // 4. The signal: the 60,000 values read back from the CSV file, in the same order
            JsonObject signal = doctor.request(ServerProtocol.GET_MONITORING_SIGNAL, signalData(sessionID, "ECG"));
            assertEquals("OK", signal.get("status").getAsString(), signal.get("info") == null ? "" : signal.get("info").getAsString());
            JsonObject data = signal.getAsJsonObject("data");
            assertEquals(ServerProtocol.SAMPLING_FREQUENCY, data.get("samplingFrequency").getAsInt());
            assertEquals("ECG", data.get("signal").getAsString());
            JsonArray values = data.getAsJsonArray("values");
            assertEquals(ServerProtocol.TOTAL_FRAMES, values.size());
            for (int sample = 0; sample < values.size(); sample += 997) {
                assertEquals(sampleValue(sample, ServerProtocol.ECG_CHANNEL), values.get(sample).getAsInt(), "sample " + sample);
            }

            // 5. The EMG of an ECG session was never recorded
            assertError(doctor.request(ServerProtocol.GET_MONITORING_SIGNAL, signalData(sessionID, "EMG")), "was not acquired");
        }
    }

    @Test
    void bothSignalsOfASessionAreReadFromTheSameFile() throws Exception {
        try (TestClient patient = new TestClient(); TestClient doctor = new TestClient()) {
            int doctorID = approvedDoctor(doctor, "dr.perez");
            int patientID = registerPatient(patient, "ana.garcia", doctorID);
            int sessionID = createSession(patient, patientID, "BOTH");
            sendRecordingOfBothChannels(patient, sessionID); // ONE recording with EMG and ECG: channels [0, 1]

            loginDoctor(doctor, "dr.perez");
            for (String signalName : new String[]{"ECG", "EMG"}) {
                int channel = ServerProtocol.EMG_CHANNEL;
                if ("ECG".equals(signalName)) {
                    channel = ServerProtocol.ECG_CHANNEL;
                }
                JsonObject signal = doctor.request(ServerProtocol.GET_MONITORING_SIGNAL, signalData(sessionID, signalName));
                assertEquals("OK", signal.get("status").getAsString(), signal.toString());
                JsonArray values = signal.getAsJsonObject("data").getAsJsonArray("values");
                assertEquals(ServerProtocol.TOTAL_FRAMES, values.size());
                assertEquals(sampleValue(12345, channel), values.get(12345).getAsInt(), signalName);
            }
        }
    }

    @Test
    void doctorCanWriteAndCorrectTheCommentOfASession() throws Exception {
        try (TestClient patient = new TestClient(); TestClient doctor = new TestClient()) {
            int doctorID = approvedDoctor(doctor, "dr.perez");
            int patientID = registerPatient(patient, "ana.garcia", doctorID);
            int sessionID = createSession(patient, patientID, "EMG");
            loginDoctor(doctor, "dr.perez");

            // A session without its recording cannot be commented yet
            assertError(doctor.request(ServerProtocol.SUBMIT_FEEDBACK, feedback(sessionID, "Too early")), "not completed");
            sendRecording(patient, sessionID, ServerProtocol.EMG_CHANNEL);

            JsonObject first = doctor.request(ServerProtocol.SUBMIT_FEEDBACK, feedback(sessionID, "Many EMG bursts.\nLet's talk on Monday."));
            assertEquals("OK", first.get("status").getAsString(), first.toString());
            JsonObject second = doctor.request(ServerProtocol.SUBMIT_FEEDBACK, feedback(sessionID, "  Fewer tics than last week.  "));
            assertEquals("OK", second.get("status").getAsString());

            JsonObject session = doctor.request(ServerProtocol.GET_PATIENT_MONITORING_SESSIONS, patientData(patientID))
                    .getAsJsonArray("data").get(0).getAsJsonObject();
            assertEquals("Fewer tics than last week.", session.get("doctorFeedback").getAsString(), "The new comment replaces the old one");
            assertTrue(session.has("feedbackTime"));

            assertError(doctor.request(ServerProtocol.SUBMIT_FEEDBACK, feedback(sessionID, "   ")), "Empty string field: feedback");
            assertError(doctor.request(ServerProtocol.SUBMIT_FEEDBACK,
                    feedback(sessionID, "x".repeat(ServerProtocol.MAX_FEEDBACK_LENGTH + 1))), "at most");

            // The patient application still accepts the session with the comment (it ignores the new fields)
            JsonObject patientView = patient.request(ServerProtocol.GET_MONITORING_SESSIONS, patientData(patientID));
            assertEquals("OK", patientView.get("status").getAsString());
        }
    }

    @Test
    void doctorCannotSeeOrCommentOnPatientsOfAnotherDoctor() throws Exception {
        try (TestClient patient = new TestClient(); TestClient doctor = new TestClient(); TestClient other = new TestClient()) {
            int doctorID = approvedDoctor(doctor, "dr.perez");
            approvedDoctor(other, "dr.lopez");
            int patientID = registerPatient(patient, "ana.garcia", doctorID);
            int sessionID = createSession(patient, patientID, "ECG");
            sendRecording(patient, sessionID, ServerProtocol.ECG_CHANNEL);

            loginDoctor(other, "dr.lopez");
            assertEquals(0, other.request(ServerProtocol.GET_ASSIGNED_PATIENTS, new JsonObject()).getAsJsonArray("data").size());
            assertError(other.request(ServerProtocol.GET_PATIENT_SIGNS_AND_SYMPTOMS, patientData(patientID)), "not one of your patients");
            assertError(other.request(ServerProtocol.GET_PATIENT_MONITORING_SESSIONS, patientData(patientID)), "not one of your patients");
            assertError(other.request(ServerProtocol.GET_MONITORING_SIGNAL, signalData(sessionID, "ECG")), "not assigned to this doctor");
            assertError(other.request(ServerProtocol.SUBMIT_FEEDBACK, feedback(sessionID, "Hello")), "not assigned to this doctor");
            // A session that does not exist is also rejected
            assertError(other.request(ServerProtocol.GET_MONITORING_SIGNAL, signalData(9999, "ECG")), "does not exist");

            assertError(other.request(ServerProtocol.GET_MONITORING_SIGNAL, signalData(sessionID, "BOTH")), "must be ECG or EMG");
        }
    }

    // Helpers: they build the same JSON as DoctorProtocol and PatientProtocol

    /** Registers a doctor and approves the account directly in the database (as the administrator would) */
    private int approvedDoctor(TestClient client, String username) throws Exception {
        JsonObject registration = client.request(ServerProtocol.DOCTOR_REGISTRATION, newDoctor(username));
        assertEquals("OK", registration.get("status").getAsString(), registration.toString());
        int doctorID = registration.getAsJsonObject("data").get("doctorID").getAsInt();
        assertTrue(database.getDoctorManager().updateAccountStatusOfDoctor(doctorID));
        return doctorID;
    }

    private void loginDoctor(TestClient client, String username) throws IOException {
        JsonObject login = client.request(ServerProtocol.DOCTOR_LOGIN, credentials(username));
        assertEquals("OK", login.get("status").getAsString(), login.toString());
    }

    /** Registers and logs in a patient; if doctorID is not -1, the patient chooses that doctor */
    private int registerPatient(TestClient client, String username, int doctorID) throws IOException {
        JsonObject user = credentials(username);
        user.addProperty("role", "PATIENT");
        int userID = client.request(ServerProtocol.USER_REGISTRATION, user).getAsJsonObject("data").get("userID").getAsInt();

        JsonObject patient = new JsonObject();
        patient.addProperty("patientID", userID);
        patient.addProperty("assignedDoctorID", -1);
        patient.addProperty("name", "Ana");
        patient.addProperty("surname", "Garcia");
        patient.addProperty("email", username + "@example.com");
        patient.addProperty("dateOfBirth", "2004-03-15");
        patient.addProperty("phoneNumber", "600123456");
        patient.addProperty("gender", "FEMALE");
        patient.add("monitoringSessionList", new JsonArray());
        assertEquals("OK", client.request(ServerProtocol.CLIENT_REGISTRATION, patient).get("status").getAsString());
        assertEquals("OK", client.request(ServerProtocol.LOGIN, credentials(username)).get("status").getAsString());

        if (doctorID != -1) {
            JsonObject choice = new JsonObject();
            choice.addProperty("patientID", userID);
            choice.addProperty("doctorID", doctorID);
            assertEquals("OK", client.request(ServerProtocol.CHOOSE_DOCTOR, choice).get("status").getAsString());
        }
        return userID;
    }

    private int createSession(TestClient client, int patientID, String signal) throws IOException {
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
        int questionnaireID = client.request(ServerProtocol.SUBMIT_SIGNS_AND_SYMPTOMS, questionnaire)
                .getAsJsonObject("data").get("signsAndSymptomsID").getAsInt();

        JsonObject session = new JsonObject();
        session.addProperty("patientID", patientID);
        session.addProperty("signsAndSymptomsID", questionnaireID);
        session.addProperty("startTime", "2026-11-29T10:15:30");
        session.addProperty("endTime", "2026-11-29T10:25:30");
        session.addProperty("monitoringState", "PENDING_SUBMISSION");
        session.addProperty("signalMeasured", signal);
        JsonObject response = client.request(ServerProtocol.SUBMIT_MONITORING_SESSION, session);
        assertEquals("OK", response.get("status").getAsString(), response.toString());
        return response.getAsJsonObject("data").get("monitoringSessionID").getAsInt();
    }

    /** Sends the 60 blocks of one channel, like NetworkTask of the patient application */
    private void sendRecording(TestClient client, int sessionID, int channel) throws IOException {
        for (int blockIndex = 0; blockIndex < ServerProtocol.TOTAL_BLOCKS; blockIndex++) {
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
                frame.add(sampleValue(blockIndex * ServerProtocol.FRAMES_PER_BLOCK + i, channel));
                frames.add(frame);
            }
            data.add("frames", frames);
            JsonObject response = client.request(ServerProtocol.SUBMIT_MONITORING, data);
            assertEquals("OK", response.get("status").getAsString(), "block " + blockIndex);
        }
    }

    /** Sends the 60 blocks of a BOTH recording: every frame has two values, [EMG, ECG], like the patient application */
    private void sendRecordingOfBothChannels(TestClient client, int sessionID) throws IOException {
        for (int blockIndex = 0; blockIndex < ServerProtocol.TOTAL_BLOCKS; blockIndex++) {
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
                frame.add(sampleValue(sample, ServerProtocol.EMG_CHANNEL));
                frame.add(sampleValue(sample, ServerProtocol.ECG_CHANNEL));
                frames.add(frame);
            }
            data.add("frames", frames);
            JsonObject response = client.request(ServerProtocol.SUBMIT_MONITORING, data);
            assertEquals("OK", response.get("status").getAsString(), "block " + blockIndex);
        }
    }

    /** Known value of each sample, different for ECG and EMG, so the test can check that nothing was mixed */
    private static int sampleValue(int sample, int channel) {
        return (sample + channel * 100) % 1024;
    }

    private static JsonObject newDoctor(String username) {
        JsonObject data = credentials(username);
        data.addProperty("name", "Juan");
        data.addProperty("surname", "Perez");
        data.addProperty("email", username + "@tictrack.demo");
        data.addProperty("doctorSpecialty", "NEUROLOGY");
        data.addProperty("gender", "MALE");
        return data;
    }

    private static JsonObject credentials(String username) {
        JsonObject data = new JsonObject();
        data.addProperty("username", username);
        data.addProperty("password", PASSWORD);
        return data;
    }

    private static JsonObject patientData(int patientID) {
        JsonObject data = new JsonObject();
        data.addProperty("patientID", patientID);
        return data;
    }

    private static JsonObject signalData(int sessionID, String signal) {
        JsonObject data = new JsonObject();
        data.addProperty("monitoringSessionID", sessionID);
        data.addProperty("signal", signal);
        return data;
    }

    private static JsonObject feedback(int sessionID, String text) {
        JsonObject data = new JsonObject();
        data.addProperty("monitoringSessionID", sessionID);
        data.addProperty("feedback", text);
        return data;
    }

    private static void assertError(JsonObject response, String expectedTextInInfo) {
        assertEquals("ERROR", response.get("status").getAsString(), response.toString());
        String info = response.get("info").getAsString();
        assertTrue(info.contains(expectedTextInInfo), "Expected \"" + expectedTextInInfo + "\" in: " + info);
    }

    /** A test client that talks to the server like DoctorServerConnection: TLS 1.3, one JSON object per line */
    private class TestClient implements AutoCloseable {
        private final SSLSocket socket;
        private final BufferedReader reader;
        private final BufferedWriter writer;

        TestClient() throws Exception {
            KeyStore trustStore = KeyStore.getInstance("PKCS12");
            try (InputStream in = DoctorActionsTest.class.getResourceAsStream("/tls/client-truststore.p12")) {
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
            writer.write(request.toString());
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