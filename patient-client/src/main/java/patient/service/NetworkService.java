package patient.service;

import patient.infrastructure.network.PatientServerConnection;
import patient.infrastructure.protocol.PatientProtocol;

import java.util.List;
import java.util.Objects;

/**
 * Manages background network operations between the patient application and the hospital server.
 */
public class NetworkService {
    private final PatientServerConnection connection; // persistent TCP connection
    private final PatientProtocol patientProtocol; // JSON text-based protocol
    private NetworkTask networkTask;
    private Thread networkThread;

    // This class owns a single PatientServerConnection instance and ensures that only one network operation uses it at a time
    /*
    * NOTE:
    * This class can maintain a reference to the same PatientServerConnection throughout the patient session,
    * ensuring that only one network operation uses it at a time.
    * This is very important as our protocol requires the patient to submit the questionnaire, receive confirmation and
    * later upload the physiological recording over the same persistent connection.
    * It coordinates the life cycle of sending and receiving messages, ensuring that requests sharing the same TCP connection do not overlap.
    * */

    /**
     * Constructor that receives a connection to the server.
     * @param connection persistent TCP connection between the patient and server
     */
    public NetworkService(PatientServerConnection connection, PatientProtocol patientProtocol) {
        this.connection = Objects.requireNonNull(connection);
        this.patientProtocol = Objects.requireNonNull(patientProtocol);
    }

    /**
     * Submits an ordinary request in a background thread.
     * @param message JSON-format string representing the signs and symptoms questionnaire
     * @return the network task
     */
    public NetworkTask submitSingleMessage(String message){
       // Guard clause to prevent the overlapping of network operations
        if(networkThread !=null && networkThread.isAlive()){
            throw new IllegalStateException("A network operation is already running");
        }

        networkTask = new NetworkTask(connection, message);
        networkThread = new Thread(networkTask);
        networkThread.start();

        return networkTask;
    }

    /**
     * Submits the physiological signal recording in blocks.
     * Each block requires an individual server confirmation.
     * @param messages JSON-format string representing the recording blocks
     * @return the network task
     */
    public NetworkTask submitMonitoring(List<String> messages){
        // Guard clause to prevent the overlapping of network operations
        if(networkThread !=null && networkThread.isAlive()){
            throw new IllegalStateException("A network operation is already running");
        }
        networkTask = new NetworkTask(connection, patientProtocol, messages);
        networkThread = new Thread(networkTask);
        networkThread.start();

        return networkTask;
    }

    /**
     * Method to check whether the network thread is alive (currently running) or not.
     * @return true if the thread is functioning or false otherwise
     */
    public boolean isNetworkThreadAlive(){
        // NOTE: this method is only for testing purposes in NetworkServiceTest
        return networkThread != null && networkThread.isAlive();
    }

}
