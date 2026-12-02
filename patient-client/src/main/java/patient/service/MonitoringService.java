package patient.service;

import patient.infrastructure.bitalino.BITalino;
import patient.infrastructure.bitalino.Frame;

import java.util.List;
import java.util.Objects;

/**
 * Central class for physiological acquisition (monitoring) functionality using Bitalino.
 * This class coordinates the connection, acquisition, stopping and session management.
 */
public class MonitoringService {
    private final BITalino bitalino;
    //private MonitoringSession monitoringSession;
    private AcquisitionTask acquisitionTask;
    private Thread acquisitionThread;


    /*
    * This class is responsible for:
    * handling monitoring failures
    * update state
    * release resources and propagate errors*/

    /**
     * Constructor that initializes a not null Bitalino device.
     * @param biTalino not null Bitalino device
     */
    public MonitoringService(BITalino biTalino){
        this.bitalino = Objects.requireNonNull(biTalino, "Bitalino cannot be null");
    }

    /**
     * Starts monitoring of physiological signals in a background thread until stopped manually.
     * @param macAddress Bitalino device MAC address
     * @param samplingFrequency sampling frequency (in Hz) at which samples are taken
     * @param channelsToAcquire channel numbers to perform the monitoring of a physiological parameter
     */
    public void startMonitoring(String macAddress, int samplingFrequency, int[] channelsToAcquire){
        this.startMonitoring(macAddress, samplingFrequency, channelsToAcquire, Integer.MAX_VALUE);
        // NOTE: we use Integer.MAX_VALUE to represent the absence of a frame limit in the acquisition
    }

    /**
     * Starts monitoring of physiological signals in a background thread until the desired number of frames is reached.
     * @param macAddress Bitalino device MAC address
     * @param samplingFrequency sampling frequency (in Hz) at which samples are taken
     * @param channelsToAcquire channel numbers to perform the monitoring of a physiological parameter
     * @param desiredFrames number of samples for each channel
     */
    public void startMonitoring(String macAddress, int samplingFrequency, int[] channelsToAcquire, int desiredFrames){ // METHOD OVERLOADING!
        // Guard clauses
        if(desiredFrames <= 0){
            throw new IllegalArgumentException("The desired number of frames must be positive");
        }
        if(acquisitionThread !=null && acquisitionThread.isAlive()){
            throw new IllegalStateException("The previous monitoring session is still finishing");
        }

        if(macAddress == null || channelsToAcquire == null){
            throw new IllegalArgumentException("Monitoring parameters cannot be null");
        }
        if(channelsToAcquire.length == 0){
            throw new IllegalArgumentException("At least one channel must be selected");
        }

        acquisitionTask = new AcquisitionTask(bitalino, macAddress, samplingFrequency, channelsToAcquire, desiredFrames);
        acquisitionThread = new Thread(acquisitionTask);
        acquisitionThread.start(); // starts the acquisition asynchronously, allowing this.startMonitoring() to return while
        //the recording continues in the background. Therefore, the Swing thread will remain responsive the entire time!
        // NOTE: Java Virtual Machine calls the run method of this thread
        // Since this thread was constructed using a separate Runnable run object, then JVM calls this run method
        // A thread is alive if it has been started and has not yet died

    }

    /**
     * Stops a monitoring session in the background thread.
     * Notice that it may take a few seconds to stop the monitoring since it has to interrupt the acquisition.
     */
    public void stopMonitoring(){
        // Guard clauses
        if(acquisitionThread == null || !acquisitionThread.isAlive()){
            throw new IllegalStateException("No monitoring session is active");
        }
        acquisitionTask.requestStop();
    }

    /**
     * Retrieves a list of recorded frames after a monitoring session has finished successfully.
     * @return list of recorded frames
     */
    public List<Frame> getRecordedFrames(){
        // Guard clauses
        if(acquisitionThread == null){
            throw new IllegalStateException("The monitoring has never been started");
        }
        if(acquisitionThread.isAlive()){
            throw new IllegalStateException("The monitoring has not finished");
        }

        // Check whether an error occurred during acquisition
        Throwable error = acquisitionTask.getAcquisitionError();
        if(error !=null){
            throw new IllegalStateException("An error occurred during the acquisition: " + error.getMessage(), error);
        }

        return acquisitionTask.getRecordedFrames();
    }

    /**
     * Method to check whether the acquisition thread is alive or not.
     * @return
     */
    public boolean isAcquisitionThreadAlive(){
        // NOTE: this method is only for testing purposes in MonitoringServiceTest
        return acquisitionThread != null && acquisitionThread.isAlive();
    }
}
