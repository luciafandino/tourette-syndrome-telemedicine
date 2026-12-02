package patient.model.enums;

/**
 * Enum that represents the states of a monitoring session, not the states of a BITalino device.
 */
public enum MonitoringState {
    PENDING_MONITORING, CANCELLED_MONITORING, IN_PROGRESS_MONITORING, FAILED_MONITORING, PENDING_SUBMISSION,
    COMPLETED_MONITORING;
    /*
    * NOTE:
    * -----> Acquisition stage
    * PENDING_MONITORING: represents the state in which a questionnaire has been submitted but the monitoring hasn't started yet
    * CANCELLED_MONITORING: represents the state in which the patient cancelled a monitoring session
    * IN_PROGRESS_MONITORING: represents the state in which the questionnaire has been successfully submitted and the patient
    * starts the monitoring
    * FAILED_MONITORING: represents the state in which an error occurred during monitoring
    *
    * -----> Submission stage
    * PENDING_SUBMISSION: represents the state in which the physiological acquisition of a monitoring session has finished,
    * but its information (questionnaire + monitoring) has not yet been completely stored in the server's database
    * COMPLETED_MONITORING: represents the state in which the monitoring has been successfully submitted to the server
    * and the patient is now waiting for its doctor's feedback
    * */
}
