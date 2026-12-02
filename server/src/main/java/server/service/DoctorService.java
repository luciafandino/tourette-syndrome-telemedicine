package server.service;

import server.exceptions.StorageException;
import server.infrastructure.serverJDBC.*;
import server.model.Doctor;
import server.model.MonitoringSession;
import server.model.Patient;
import server.model.SignsAndSymptoms;

import java.time.LocalDateTime;
import java.util.List;

/**
 * This class is responsible for handling doctor profiles, assigned patients, authorised access to clinical information, and
 * doctor feedback.
 */
public class DoctorService {
    /*
    TODO
    getMonitoringSignal()
     */
    private final DoctorManagerJDBC doctorManager;
    private final PatientManagerJDBC patientManager;
    private final SignsAndSymptomsManagerJDBC signsAndSymptomsManager;
    private final MonitoringSessionManagerJDBC monitoringSessionManager;

    /**
     * Constructor for the DoctorService class that initialises the managers for those tables involved in actions handled by this class.
     * @param doctorManager DoctorManagerJDBC object.
     * @param patientManager PatientManagerJDBC object.
     * @param monitoringSessionManager MonitoringSessionManagerJDBC object.
     * @param signsAndSymptomsManager SignsAndSymptomsManagerJDBC object.
     */
    public DoctorService(DoctorManagerJDBC doctorManager, PatientManagerJDBC patientManager, SignsAndSymptomsManagerJDBC
            signsAndSymptomsManager, MonitoringSessionManagerJDBC monitoringSessionManager) {
        this.doctorManager = doctorManager;
        this.patientManager = patientManager;
        this.signsAndSymptomsManager = signsAndSymptomsManager;
        this.monitoringSessionManager = monitoringSessionManager;
    }

    /**
     * Method that returns the data of one doctor (used by CHOOSE_DOCTOR to check that the doctor is approved).
     * @param doctorID ID of the doctor (the same as its user ID).
     * @return the doctor, or null if it does not exist.
     */
    public Doctor getDoctorById(int doctorID){
        if(doctorID <= 0){
            throw new IllegalArgumentException("Invalid doctor ID");
        }
        try {
            return doctorManager.getDoctorByUserId(doctorID);
        } catch(StorageException e){
            throw new IllegalStateException("Error finding the doctor ", e);
        }
    }

    /**
     * Method that returns the patients that chose this doctor (GET_ASSIGNED_PATIENTS).
     * @param doctorID ID of the logged-in doctor.
     * @return the patients of the doctor, each one with its monitoring sessions.
     */
    public List<Patient> getAssignedPatients(int doctorID){
        if(doctorID <= 0){
            throw new IllegalArgumentException("Invalid doctor ID");
        }
        try {
            return patientManager.getPatientsByDoctorId(doctorID);
        } catch(StorageException e){
            throw new IllegalStateException("Error finding the patients of the doctor ", e);
        }
    }

    /**
     * Method that receives a patient ID as parameter and calls the appropriate method from MonitoringSessionManagerJDBC
     * that retrieves a list of all the MonitoringSession instances associated to that patient.
     * @param patientID int variable that contains the ID of the patient whose sessions we want to retrieve.
     * @return a list of monitoring sessions associated to the patient.
     */
    public List<MonitoringSession> getPatientsMonitoringSessions(int patientID){
        // First, we check that both received IDs are valid
        if(patientID <= 0 ){
            throw new IllegalArgumentException("Invalid patient ID");
        }

        try{
            return monitoringSessionManager.getMonitoringSessionsByPatientID(patientID);
        } catch(StorageException e){
            throw new IllegalStateException("Error retrieving monitoring sessions ", e);
        }
    }

    /**
     * Method that returns all the signs and symptoms questionnaires of a patient (GET_SIGNS_AND_SYMPTOMS_QUESTIONNAIRES).
     * @param patientID ID of the patient.
     * @return list of questionnaires (empty if the patient has not sent any).
     */
    public List<SignsAndSymptoms> getPatientsSignsAndSymptomsQuestionnaires(int patientID){
        if(patientID <= 0){
            throw new IllegalArgumentException("Invalid patient ID");
        }
        try{
            return signsAndSymptomsManager.getSignsAndSymptomsByPatientID(patientID);
        } catch(StorageException e){
            throw new IllegalStateException("Error retrieving the signs and symptoms questionnaires ", e);
        }
    }

    /**
     * Method that saves the comment of the doctor about a monitoring session (SUBMIT_FEEDBACK), together with the
     * date and time of the server. A new comment replaces the previous one.
     * @param monitoringSessionID ID of the monitoring session.
     * @param feedback text written by the doctor.
     */
    public void saveDoctorFeedback(int monitoringSessionID, String feedback){
        if(monitoringSessionID <= 0){
            throw new IllegalArgumentException("Invalid monitoring session ID");
        }
        validateNotBlank(feedback, "The feedback cannot be empty");
        try{
            monitoringSessionManager.saveDoctorFeedback(monitoringSessionID, feedback, LocalDateTime.now());
        } catch(StorageException e){
            throw new IllegalStateException("Error saving the feedback ", e);
        }
    }


    // TODO SEE IF WE HAVE TO DELETE THESE 2 METHODS

    /**
     * Method that returns one questionnaire. The server uses it to check that a new monitoring session is linked to
     * a questionnaire of the same patient.
     * @param signsAndSymptomsID ID of the questionnaire.
     * @return the questionnaire, or null if it does not exist.
     */
    public SignsAndSymptoms getSignsAndSymptomsById(int signsAndSymptomsID){
        if(signsAndSymptomsID <= 0){
            throw new IllegalArgumentException("Invalid signs and symptoms ID");
        }
        try{
            return signsAndSymptomsManager.getSignsAndSymptomsByID(signsAndSymptomsID);
        } catch(StorageException e){
            throw new IllegalStateException("Error retrieving the signs and symptoms questionnaire ", e);
        }
    }

    /**
     * Method that returns one monitoring session. The server uses it to check that a doctor only reads the signals
     * of his/her own patients and only comments on their sessions.
     * @param monitoringSessionID ID of the monitoring session.
     * @return the monitoring session, or null if it does not exist.
     */
    public MonitoringSession getMonitoringSessionById(int monitoringSessionID){
        if(monitoringSessionID <= 0){
            throw new IllegalArgumentException("Invalid monitoring session ID");
        }
        try{
            return monitoringSessionManager.getMonitoringSessionByID(monitoringSessionID);
        } catch(StorageException e){
            throw new IllegalStateException("Error retrieving the monitoring session ", e);
        }
    }


    /**
     * Private method used for checking that parameters are not null, so we can proceed with the desired operation.
     * @param field field to check.
     * @param exceptionMessage message to be thrown in the exception if the field happens to be null.
     */
    private void validateNotBlank(String field, String exceptionMessage){
        if(field == null || field.isBlank()){
            throw new IllegalArgumentException(exceptionMessage);
        }
    }
}
