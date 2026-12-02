package server.infrastructure.network;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.Objects;

import server.controller.ServerController;
import server.infrastructure.protocol.ServerProtocol;
import server.service.AuthenticationService;
import server.service.DoctorService;
import server.service.MonitoringService;
import server.service.PatientService;
import server.infrastructure.security.TlsServerSocketFactory;
import server.infrastructure.logging.ServerLog;

/**
 * This class is responsible for starting/stopping the ServerSocket, accepting concurrent client connections,
 * tracking active clients, and checking connected clients before shutting down.
 */
public class HospitalServer {
    // TODO DO NOT USE THE SAME PORT THAT I USED IN PatientServerConnectionTest. OTHERWISE, IT WOULD GIVE AN ERROR
    // TODO PORT 0 TELLS THE OPERATING SYSTEM TO ASSIGN AN AVAILABLE PORT AUTOMATICALLY

    private final int portNumber;
    // Shared by all the clients: they are given to the new ServerController of every new client
    private final ServerProtocol serverProtocol;
    private final AuthenticationService authenticationService;
    private final PatientService patientService;
    private final DoctorService doctorService;
    private final MonitoringService monitoringService;
    private final List<ClientHandler> activeClients = new CopyOnWriteArrayList<>(); // list that contains all the ClientHandler objects that are active

    private ServerSocket serverSocket;
    private volatile boolean running = false; // variable to know if the server should keep accepting connections or shut down
    private int clientCounter = 0; // only used by the accept thread, to give each client a number

    /**
     * Constructor of HospitalServer.
     * @param port port where the server listens (9000 by default in ServerMain).
     * @param serverProtocol JSON text-based protocol, shared by all the clients
     * @param authenticationService registration and login
     * @param patientService patient profile and choice of doctor
     * @param doctorService doctor profile and assigned patients
     * @param monitoringService questionnaires, monitoring sessions, recordings and feedback
     */
    public HospitalServer(int port, ServerProtocol serverProtocol, AuthenticationService authenticationService,
                          PatientService patientService, DoctorService doctorService, MonitoringService monitoringService){
        this.portNumber = port;
        this.serverProtocol = Objects.requireNonNull(serverProtocol, "The server protocol cannot be null");
        this.authenticationService = Objects.requireNonNull(authenticationService, "The authentication service cannot be null");
        this.patientService = Objects.requireNonNull(patientService, "The patient service cannot be null");
        this.doctorService = Objects.requireNonNull(doctorService, "The doctor service cannot be null");
        this.monitoringService = Objects.requireNonNull(monitoringService, "The monitoring service cannot be null");
    }

    /**
     * Method that opens the TLS server socket and starts accepting clients in a background thread.
     * It returns as soon as the port is open, so the console (or a GUI) can keep working while clients connect.
     * @throws IOException if the server socket cannot be created (for example, the port is already in use).
     */
    public void start() throws IOException {
        if(running){
            throw new IllegalStateException("The server is already running");
        }
        serverSocket = TlsServerSocketFactory.create(portNumber); // TLS 1.3 server socket (encrypted connections)
        running = true;
        // The clients are accepted in a background thread, so that the administrator window keeps working
        Thread acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptClients();
            }
        }, "accept-clients");
        acceptThread.start();
        ServerLog.info("Hospital server listening on port " + portNumber + " (TLS 1.3)");
    }

    /**
     * Method that waits and accepts new clients whenever the volatile running variable is true.
     * Every accepted client gets its own ClientHandler running in its own thread.
     */
    private void acceptClients(){
        while(running){
            try{
                Socket clientSocket = serverSocket.accept(); // we accept the new client (blocks until one connects)
                clientCounter++;
                // Each client gets its own ServerController (it remembers who is logged in on THIS connection)
                ServerController controller = new ServerController(serverProtocol, authenticationService,
                        patientService, doctorService, monitoringService);
                // we create a ClientHandler object out of the accepted client's socket, with its own ServerController
                ClientHandler handler = new ClientHandler(clientSocket, this, controller, "Client " + clientCounter);
                activeClients.add(handler); // we add the ClientHandler object to out lit of active clients
                Thread clientThread = new Thread(handler, "client-" + clientCounter); // one thread per client
                clientThread.start(); // run() of ClientHandler starts in parallel; this loop goes back to accept()
            }catch(IOException e){
                if(running){ // if the volatile variable is true, we handle the accept error leaving the server connected
                    ServerLog.error("Error accepting a client: " + e.getMessage());
                }
                // if running is false, stop() closed the server socket on purpose: the loop ends
            }
        }
        ServerLog.info("The server does not accept clients any more");
    }


    /**
     * Method tht retrieves the amount of connected clients.
     * @return the size of the list (the amount of active clients)
     */
    public int getConnectedClientCount(){
        return activeClients.size();
    }

    /**
     * Method that checks whether there are active clients or not. This is required in order to determine when the server can shut down and when
     * it cannot.
     * @return true if there are connected clients or false otherwise.
     */
    public boolean hasConnectedClients(){
        return !activeClients.isEmpty();
    }

    /**
     * Method that returns a copy of the list of active clients (for the "status" command of the console).
     * @return copy of the list, so nobody can change the real list from outside.
     */
    public List<ClientHandler> getActiveClients(){
        return List.copyOf(activeClients);
    }

    /**
     * @return true while the server is accepting clients.
     */
    public boolean isRunning(){
        return running;
    }

    /**
     * @return the port where the server listens. With port 0 the operating system chooses a free port, and this
     * method returns the real one once the server has started (the tests use that).
     */
    public int getPortNumber(){
        ServerSocket socket = serverSocket;
        if (socket != null && socket.isBound()) {
            return socket.getLocalPort();
        }
        return portNumber;
    }
    /**
     * Method that removes a client from the list of active clients. The method receives a ClientHandler method which is removed from the list.
     * @param handler CLientHandler object.
     */
    public void removeClient(ClientHandler handler){
        activeClients.remove(handler);
    }

    /**
     * Method that stops the server.
     * @param forcedClose boolean variable that is true whenever we are forced to close the server or false otherwise.
     * @throw IOException
     */
    public void stop(boolean forcedClose) throws IOException{
        // If we are not forced to stop the server and there are client/s connected, we throw an exception
        if(!forcedClose && hasConnectedClients()){
            throw new IllegalStateException("There are still " + getConnectedClientCount() + " connected client(s).");
        }

        running = false;
        // If the server socket is not null and it is not close already, we close it
        if(serverSocket != null && !serverSocket.isClosed()){
            serverSocket.close();
        }

        // After closing the server, we close all the active clients (if it has)
        if(hasConnectedClients()){
            for(ClientHandler client : activeClients){
                client.closeQuietly();
            }
            activeClients.clear();

        }
    }
}