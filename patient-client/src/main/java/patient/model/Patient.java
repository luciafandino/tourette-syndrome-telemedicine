package patient.model;

import patient.exceptions.InvalidInputException;
import patient.model.enums.Gender;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * This class stores the personal information of a patient and its monitoring sessions.
 */
public class Patient {

    private final int patientID;
    // Final because a patient is assigned a userID instantly when created (the user ID comes within the server's response after RegistrationStep1)
    private int assignedDoctorID; // Not final to enable a patient to change its doctor
    private String name;
    private String surname;
    private String email;
    private LocalDate dateOfBirth;
    private String phoneNumber;
    private Gender gender;
    private final List<MonitoringSession> monitoringSessionList; // parametric polymorphism; final because the reference to the List will never change


    /**
     * Fully parametrized constructor. This constructor is used to create objects of Patient from information retrieved
     * from the DB. That is, this constructor is used to create instances of already registered patients and to operate with them.
     * @param patientID unique identifier of the patient
     * @param assignedDoctorID identification of the assigned doctor. It can be mutable
     * @param name patient's name
     * @param surname patient's surname
     * @param email patient's email address
     * @param dateOfBirth patient's date of birth in format DD-MM-YY
     * @param phoneNumber patient's phone number
     * @param gender patient's sex
     * @param monitoringSessionList list of the monitoring sessions of a patient
     */
    public Patient(int patientID, int assignedDoctorID, String name, String surname, String email, LocalDate dateOfBirth,
                   String phoneNumber, Gender gender, List<MonitoringSession> monitoringSessionList) throws InvalidInputException {
        // Guard clauses
        if(!isDateValid(dateOfBirth)){
            throw new InvalidInputException("Invalid date of birth", "must be past and from 1906 onwards");
        }
        if(!isPhoneNumberValid(phoneNumber)){
            throw new InvalidInputException("Invalid phone number", "must be 15 digits or less");
        }
        if(patientID <= 0){ // Technically, this could never happen since the ID is automatically assigned by the database
            //However, we include this sanity check as it is a good practice if we decide to change our DB provider in the future
            throw new InvalidInputException("Invalid patient ID", "The patient ID must be positive");
        }
        this.patientID = patientID;
        this.assignedDoctorID = assignedDoctorID;
        this.name = name;
        this.surname = surname;
        this.email = email;
        this.dateOfBirth = dateOfBirth;
        this.phoneNumber = phoneNumber;
        this.gender = gender;
        this.monitoringSessionList = monitoringSessionList;
    }

    /**
     * Constructor that initializes a Patient object with no assigned doctor and an empty list of monitoring sessions.
     * This constructor is used to register new patients into the program.
     * @param patientID unique identifier of the patient
     * @param name patient's name
     * @param surname patient's surname
     * @param email patient's email address
     * @param dateOfBirth patient's date of birth in format DD-MM-YY
     * @param phoneNumber patient's phone number
     * @param gender patient's sex
     */
    public Patient(int patientID, String name, String surname, String email, LocalDate dateOfBirth, String phoneNumber,
                   Gender gender) throws InvalidInputException {

        this(patientID, -1, name, surname, email, dateOfBirth, phoneNumber, gender, new ArrayList<>());
    }


    /**
     * Method that checks whether the birthdate introduced by the user is valid (a past or the current date)
     * @param birthDate date introduced by the user
     * @return true if the date is valid and false if it is not
     */
    private boolean isDateValid(LocalDate birthDate){
        LocalDate now = LocalDate.now();
        //If the birthday is in the future or if the year is smaller than 1906 it is not valid and a false will be returned.
        if (birthDate.isAfter(now) || birthDate.getYear() < 1906 || birthDate.getDayOfMonth() < 1  || birthDate.getDayOfMonth() > 31
                || birthDate.getMonthValue() <1 || birthDate.getMonthValue() > 12) {
            return false;
        }
        return true;
    }

    /**
     * Method that checks whether the phone number introduced by the user is valid
     * @param phoneNumber phone number introduced by the user
     * @return true if the phone number is valid and false if it is not
     */
    private boolean isPhoneNumberValid(String phoneNumber){
        int digitLimit = 15;
        //If the phone number is larger than 15 digits or if introduced digits are not all numbers.
        if (phoneNumber.length() > 15 || !phoneNumber.chars().allMatch(Character::isDigit)){
            return false;
        }
        return true;
    }

    // Getters

    public int getPatientID() {
        return patientID;
    }

    public int getAssignedDoctorID() {
        return assignedDoctorID;
    }

    public String getName() {
        return name;
    }

    public String getSurname() {
        return surname;
    }

    public String getEmail() {
        return email;
    }

    public LocalDate getDateOfBirth() {
        return dateOfBirth;
    }

    public String getPhoneNumber() {
        return phoneNumber;
    }

    public Gender getGender() {
        return gender;
    }

    public List<MonitoringSession> getMonitoringSessionList() {
        return monitoringSessionList;
    }


    // Setters

    public void setName(String name) {
        this.name = name;
    }

    public void setSurname(String surname) {
        this.surname = surname;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public void setDateOfBirth(LocalDate dateOfBirth) {

        this.dateOfBirth = dateOfBirth;
    }

    public void setPhoneNumber(String phoneNumber) {
        this.phoneNumber = phoneNumber;
    }

    public void setAssignedDoctorID(int assignedDoctorID) {
        this.assignedDoctorID = assignedDoctorID;
    }
}
