package server.infrastructure.network;

import server.controller.ServerController;
import server.infrastructure.logging.ServerLog;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * This class is responsible for managing communication with one connected client, receiving JSON newline delimited messages according to
 * the established in our protocol, forwarding them to the controller and closing the connection.
 */
public class ClientHandler implements Runnable{

    private final Socket socket;
    private final HospitalServer server;
    private final ServerController controller; // answers the requests of THIS client (one controller per connection)
    private final String clientName; // for example "Client 3", used in the console messages

    private BufferedReader reader;
    private BufferedWriter writer;

    /**
     * Constructor of ClientHandler that sets its fields.
     * @param socket Socket object that represents the client's socket.
     * @param server HospitalServer object that is in charge of handling this particular thread (this client connection).
     * @param controller ServerController object that turns each request of this client into a response.
     * @param clientName name of the client in the console messages.
     */
    public ClientHandler(Socket socket, HospitalServer server, ServerController controller, String clientName){
        this.socket = socket;
        this.server = server;
        this.controller = controller;
        this.clientName = clientName;
        this.controller.setClientName(clientName);
    }

    @Override
    public void run(){
        try{
            // We instantiate both BufferedReader and BufferedWriter
            reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            writer = new BufferedWriter((new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)));
            ServerLog.info(clientName + " connected from " + socket.getRemoteSocketAddress());

            String incomingJson;
            while((incomingJson = reader.readLine()) != null){ // with TLS, the first readLine() also does the handshake
                if(incomingJson.isBlank()){
                    continue; // empty lines are not messages: we ignore them
                }
                // The controller never throws: a wrong request becomes an ERROR response and the connection stays open
                String responseJson = controller.handleRequest(incomingJson);
                sendMessage(responseJson);
            }
            // readLine() returned null: the client closed the connection normally
            ServerLog.info(clientName + " disconnected");
        } catch (IOException e){
            // The client disconnected abruptly, the network failed, the TLS handshake failed or the server is stopping
            ServerLog.info(clientName + " connection closed: " + e.getMessage());
        } finally{
            controller.connectionClosed(); // cancels the unfinished recordings of this client
            // We use the reomove client method of HospitalServer and pass the current ClientHandler by parameter
            server.removeClient(this);
            closeQuietly(); // we always release the socket
        }
    }

    /**
     * Method responsible for writing a received JSON message only if the writer is not null and the client's socket is open.
     * @param jsonMessage String variable that contains the JSON message.
     * @throws IOException if there is an unexpected event related to the use of the Writer object or if the message's frame is not the expected.
     */
    public synchronized void sendMessage(String jsonMessage) throws IOException{
        // Guard clauses
        if(writer == null || socket.isClosed()){
            throw new IOException("Client connection is closed.");
        }

        if(jsonMessage == null || jsonMessage.isBlank() || jsonMessage.contains("\n") || jsonMessage.contains("\r")){ // Validate the message framing
            // NOTE: checking if the message contains "\n" or "\r" is crucial because bufferedReader.readLine() stops reading when it finds those characters
            throw new IllegalArgumentException("Message must be non-empty and contain no line brakes");
            // TODO SHOULD THIS BE A PERSONALIZED EXCEPTION "change of protocol" or " unexpected protocol" or sth like this??
        }

        // Send JSON text
        writer.write(jsonMessage); // writes the message to the socket's output stream
        writer.write('\n'); // adds the delimiter indicating the end of the message according to our message framing design
        writer.flush(); // flushes the stream
    }

    /**
     * Method responsible for closing client connections to the server through sockets. This method is used in HospitalServer when we close
     * the server.
     */
    public void closeQuietly(){
        try{
            // We close the client's socket only if it is not null and if it is not closed
            if(socket != null && !socket.isClosed()){
                socket.close();
            }
        } catch(IOException e){
            // Nothing else can be done: the socket is being discarded anyway
            }
    }
    /**
     * @return the name of this client in the console, for example "Client 3"
     */
    public String getClientName(){
        return clientName;
    }

    /**
     * @return IP address and port of the client, for example "/192.168.1.4:51001"
     */
    public String getRemoteAddress(){
        return String.valueOf(socket.getRemoteSocketAddress());
    }

    /**
     * @return the ID of the patient logged in on this connection, or null if nobody has logged in yet
     */
    public Integer getLoggedInPatientID(){
        return controller.getLoggedInPatientID();
    }

    /**
     * @return the ID of the doctor logged in on this connection (doctor application), or null
     */
    public Integer getLoggedInDoctorID(){
        return controller.getLoggedInDoctorID();
    }
}