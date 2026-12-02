package server.service;

import server.exceptions.StorageException;
import server.infrastructure.serverJDBC.*;
import server.model.Doctor;
import server.model.MonitoringSession;
import server.model.Patient;
import server.model.SignsAndSymptoms;
import server.model.enums.AccountStatus;

import java.util.List;

/**
 * This class is responsible for handling patient profiles, personal information updates, available doctors, and doctor assignment.
 */
public class PatientService {

    private final DoctorManagerJDBC doctorManager;
    private final PatientManagerJDBC patientManager;
    private final SignsAndSymptomsManagerJDBC signsAndSymptomsManager;
    private final MonitoringSessionManagerJDBC monitoringSessionManager;

    /**
     * Constructor for the PatientService class that initialises the managers for those tables involved in actions handled by this class.
     * @param doctorManager DoctorManagerJDBC object.
     * @param patientManager PatientManagerJDBC object.
     */
    public PatientService(DoctorManagerJDBC doctorManager, PatientManagerJDBC patientManager,
                          SignsAndSymptomsManagerJDBC signsAndSymptomsManager, MonitoringSessionManagerJDBC monitoringSessionManager) {
        this.doctorManager = doctorManager;
        this.patientManager = patientManager;
        this.signsAndSymptomsManager = signsAndSymptomsManager;
        this.monitoringSessionManager = monitoringSessionManager;
    }

    /**
     * Method that returns the data of one patient (used by UPDATE_PATIENT_INFO to keep the fields that do not change).
     * @param patientID ID of the patient (the same as its user ID).
     * @return the patient, or null if it does not exist.
     */
    public Patient getPatientById(int patientID){
        if(patientID <= 0){
            throw new IllegalArgumentException("Invalid patient ID");
        }
        try {
            return patientManager.getPatientByUserId(patientID);
        } catch(StorageException e){
            throw new IllegalStateException("Error finding the patient ", e);
        }
    }

    /**
     * Method that receives a Patient instance and calls the appropriate method of PatientManagerJDBC to update the patient's data.
     * If the operation is unsuccessful, then we throw an exception.
     * @param patient Patient object that contains the information we want to update in the database.
     */
    public void updatePatientsData(Patient patient){
        // First, we check that all the fields are initialized using the validateNotBlank private method
        validateNotBlank(patient.getName(), "Name is required");
        validateNotBlank(patient.getSurname(), "Surname is required");
        validateNotBlank(patient.getEmail(), "Email is required");
        validateNotBlank(patient.getPhoneNumber(), "Phone number is requires");
        validateNotBlank(patient.getDateOfBirth().toString(), "Date of birth is required");
        validateNotBlank(patient.getGender().toString(), "Gender is required");

        try{
            boolean successfulUpdate = patientManager.updatePatientsData(patient);

            if(!successfulUpdate){
                throw new IllegalStateException("Error updating the patient's information");
            }
        } catch(StorageException e){
            throw new IllegalStateException("Error assigning the doctor ", e);
        }
    }

    /**
     * Method tht retrieves the list of approved doctors.
     * @return a list of Doctor objects.
     */
    public List<Doctor> getAvailableDoctors(){
        try {
            return doctorManager.getListOfDoctorsByStatus(AccountStatus.APPROVED);
        } catch(StorageException e){
            throw new IllegalStateException("Error finding doctors ", e);
        }
    }

    /**
     * Doctor that receives two IDS (one of a patient and another one of a doctor and sets the received doctor ID as
     * the ID of the assigned doctor field of Patient of patientID received within the patients tble.
     * @param patientID int variable that contains the ID of the patient.
     * @param doctorID int variable that contains the ID of the doctor.
     */
    public void assignDoctorToPatient(int patientID, int doctorID){
        // First, we check that both received IDs are valid
        if(patientID <= 0 ){
            throw new IllegalArgumentException("Invalid patient ID");
        } else if(doctorID <= 0){
            throw new IllegalArgumentException("Invalid doctor ID");
        }
        try {
            boolean doctorAssignedSuccessfully = patientManager.updateAssignedDoctor(patientID, doctorID);

            if(!doctorAssignedSuccessfully){
                throw new IllegalStateException("Error assigning the doctor ");
            }

        } catch(StorageException e){
            throw new IllegalStateException("Error assigning the doctor ", e);
        }
    }

    // TODO SEE IF WE CAN DELETE THESE 2 METHODS
    /**
     * Method that receives a signs and symptoms questionnaire by parameter and calls the appropriate method of
     * SignsAndSymptomsManagerJDBC in order to insert the questionnaire in the database.
     * @param questionnaire SignsAndSymptoms instance.
     * @return the generated ID for the questionnaire once it is inserted in the database.
     */
    public int submitSignsAndSymptoms(SignsAndSymptoms questionnaire){
        // First, we check that all the fields are initialized using the validateNotBlank private method
        // TODO CHECK IF THE QUESTIONNAIRE FIELDS ARE NULL OR NOT??
//        validateNotBlank(questionnaire.getDailyLifeInterferenceLevel(), "Daily life interference level is required");
//        validateNotBlank(questionnaire.getFatigueLevel(), "Fatigue level is required");
//        validateNotBlank(questionnaire.getHasMotorTics().toString(), "Email is required");
//        validateNotBlank(patient.getPhoneNumber(), "Phone number is requires");
//        validateNotBlank(patient.getDateOfBirth().toString(), "Date of birth is required");
//        validateNotBlank(patient.getGender().toString(), "Gender is required");

        try {
            boolean successfulInsertion = signsAndSymptomsManager.insertSignsAndSymptoms(questionnaire);

            if(successfulInsertion){
                return questionnaire.getSignsAndSymptomsID();
            }
            throw new IllegalArgumentException("Error inserting the signs and symptoms questionnaire in the database");

        } catch(StorageException e){
            throw new IllegalStateException("Error inserting the signs and symptoms questionnaire ", e);
        }
    }

    /**
     * Method that receives a monitoring session object by parameter and calls the appropriate method of
     * MonitoringSessionManagerJDBC in order to insert the session in the database.
     * @param monitoringSession MonitoringSession instance.
     * @return the generated ID for the session once it is inserted in the database.
     */
    public int submitMonitoringSession(MonitoringSession monitoringSession){
        // First, we check that all the fields are initialized using the validateNotBlank private method
        // TODO CHECK IF THE MONITORING SESSION FIELDS ARE NULL OR NOT??
//        validateNotBlank(questionnaire.getDailyLifeInterferenceLevel(), "Daily life interference level is required");
//        validateNotBlank(questionnaire.getFatigueLevel(), "Fatigue level is required");
//        validateNotBlank(questionnaire.getHasMotorTics().toString(), "Email is required");
//        validateNotBlank(patient.getPhoneNumber(), "Phone number is requires");
//        validateNotBlank(patient.getDateOfBirth().toString(), "Date of birth is required");
//        validateNotBlank(patient.getGender().toString(), "Gender is required");

        try {
            boolean successfulInsertion = monitoringSessionManager.insertMonitoringSession(monitoringSession);

            if(successfulInsertion){
                return monitoringSession.getMonitoringSessionID();
            }
            throw new IllegalArgumentException("Error inserting the monitoring session in the database");

        } catch(StorageException e){
            throw new IllegalStateException("Error inserting the monitoring session ", e);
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
