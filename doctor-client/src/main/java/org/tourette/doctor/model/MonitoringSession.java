package org.tourette.doctor.model;

import org.tourette.doctor.model.enums.MonitoringState;
import org.tourette.doctor.model.enums.SignalMeasured;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * A monitoring session of a patient, as the server sends it to the doctor (GET_PATIENT_MONITORING_SESSIONS and
 * inside each Patient of GET_ASSIGNED_PATIENTS).
 * <p>
 * Besides the data that the patient sent (times, state, signals), it has the information that only the doctor
 * application uses: which signal files the server has received and the comment of the doctor.
 * The field names are exactly the same as in the server's MonitoringSession class (Gson matches them by name).
 */
public class MonitoringSession {

    private final int monitoringSessionID;
    private final int patientID;
    private final int signsAndSymptomsID; // the questionnaire that the patient filled in before this monitoring
    private final LocalDateTime startTime;
    private final LocalDateTime endTime;
    private final MonitoringState monitoringState;
    private final SignalMeasured signalMeasured;

    // Information for the doctor
    private final boolean ecgSignalReceived;   //true if the server has the complete ECG of this session
    private final boolean emgSignalReceived;   // true if the server has the complete EMG of this session
    private final String doctorFeedback;       //comment of the doctor, or null if there is no comment yet
    private final LocalDateTime feedbackTime;  // when the comment was saved, or null

    /**
     * Complete constructor (Gson does not need it, but the tests and the views use it).
     */
    public MonitoringSession(int monitoringSessionID, int patientID, int signsAndSymptomsID, LocalDateTime startTime,
                             LocalDateTime endTime, MonitoringState monitoringState, SignalMeasured signalMeasured,
                             boolean ecgSignalReceived, boolean emgSignalReceived, String doctorFeedback,
                             LocalDateTime feedbackTime) {
        this.monitoringSessionID = monitoringSessionID;
        this.patientID = patientID;
        this.signsAndSymptomsID = signsAndSymptomsID;
        this.startTime = startTime;
        this.endTime = endTime;
        this.monitoringState = monitoringState;
        this.signalMeasured = signalMeasured;
        this.ecgSignalReceived = ecgSignalReceived;
        this.emgSignalReceived = emgSignalReceived;
        this.doctorFeedback = doctorFeedback;
        this.feedbackTime = feedbackTime;
    }

    public int getMonitoringSessionID() {
        return monitoringSessionID;
    }

    public int getPatientID() {
        return patientID;
    }

    public int getSignsAndSymptomsID() {
        return signsAndSymptomsID;
    }

    public LocalDateTime getStartTime() {
        return startTime;
    }

    public LocalDateTime getEndTime() {
        return endTime;
    }

    public MonitoringState getMonitoringState() {
        return monitoringState;
    }

    public SignalMeasured getSignalMeasured() {
        return signalMeasured;
    }

    public boolean isEcgSignalReceived() {
        if(monitoringState.equals(MonitoringState.COMPLETED_MONITORING) && (signalMeasured.equals(SignalMeasured.ECG) ||
                signalMeasured.equals(SignalMeasured.BOTH))){
            return ecgSignalReceived;
        } else{
            return false;
        }
    }

    public boolean isEmgSignalReceived() {
        if(monitoringState.equals(MonitoringState.COMPLETED_MONITORING) && (signalMeasured.equals(SignalMeasured.EMG) ||
                signalMeasured.equals(SignalMeasured.BOTH))){
            return emgSignalReceived;
        } else{
            return false;
        }
    }

    public String getDoctorFeedback() {
        return doctorFeedback;
    }

    public LocalDateTime getFeedbackTime() {
        return feedbackTime;
    }

    /** @return true if the doctor has already written a comment about this session */
    public boolean hasFeedback() {
        return doctorFeedback != null && !doctorFeedback.isBlank();
    }

    /** @return true if the session has at least one signal to look at and the doctor has not commented on it yet */
    public boolean isWaitingForFeedback() {
        return (ecgSignalReceived || emgSignalReceived) && !hasFeedback();
    }

    /**
     * @return duration of the monitoring in seconds (600 for a complete recording of 10 minutes), or -1 if a time is
     * missing
     */
    public long getDurationSeconds() {
        if (startTime == null || endTime == null) {
            return -1;
        }
        return Duration.between(startTime, endTime).getSeconds();
    }
}