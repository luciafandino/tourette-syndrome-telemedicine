package server.model.enums;

/**
 * Enum that represents the states of a monitoring session, not the states of a BITalino device.
 */
public enum MonitoringState {
    PENDING_MONITORING, IN_PROGRESS_MONITORING, PENDING_SUBMISSION, COMPLETED_MONITORING, FAILED_MONITORING, CANCELLED_MONITORING;
    /*
    * NOTE:
    * PENDING_MONITORING: represents the state in which a questionnaire has been submitted but the monitoring hasn't started yet
    * IN_PROGRESS_MONITORING: represents the state in which the questionnaire has been successfully submitted and the patient
    * starts the monitoring
    * COMPLETED_MONITORING: represents the state in which the monitoring has been successfully submitted to the server
    * and the patient is now waiting for its doctor's feedback
    * FAILED_MONITORING: represents the state in which an error occurred during monitoring. It does not necessarily mean that
    * Bitalino failed, it could also mean that the physiological data could not be successfully submitted to the server
    * CANCELLED_MONITORING: represents the state in which the patient cancelled a monitoring session
    * PENDING_SUBMISSION: the recording is finished and the session is saved, but the server has not received all
    *the signal blocks yet (same value as in the patient application, so that Gson can read it)
    */
}
