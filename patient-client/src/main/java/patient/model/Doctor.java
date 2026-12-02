package patient.model;

import patient.exceptions.InvalidInputException;
import patient.model.enums.AccountStatus;
import patient.model.enums.DoctorSpecialty;
import patient.model.enums.Gender;

public class Doctor {
    private final int doctorID;
    // Final because a patient is assigned a userID instantly when created (the user ID comes within the server's response after RegistrationStep1)
    private String name;
    private String surname;
    private String email;
    private DoctorSpecialty doctorSpecialty;
    private Gender gender;
    private AccountStatus status;

    /**
     * Complete constructor for the doctor class.
     * @param doctorID ID of the doctor.
     * @param name String variable.
     * @param surname String variable.
     * @param email String variable.
     * @param doctorSpecialty DoctorSpecialty variable.
     * @param gender Gender variable.
     * @param status AccountStatus variable.
     */
    public Doctor(int doctorID, String name, String surname, String email, DoctorSpecialty doctorSpecialty,
                  Gender gender, AccountStatus status) throws InvalidInputException{
        // Guard clause
        if(doctorID <= 0){ // Technically, this could never happen since the ID is automatically assigned by the database
            //However, we include this sanity check as it is a good practice if we decide to change our DB provider in the future
            throw new InvalidInputException("Invalid doctor ID", "The doctor ID must be positive");
        }
        this.doctorID = doctorID;
        this.name = name;
        this.surname = surname;
        this.email = email;
        this.doctorSpecialty = doctorSpecialty;
        this.gender = gender;
        this.status = status;
    }

    /**
     * Constructor of Doctor class where the doctorID is set to null and the AccountStatus is set to PENDING_APPROVAL.
     * That is, this constructor is used for registering new doctors (creating new objects of Doctor locally, which are assigned a null
     * ID because the ID is determined in the DB when they are inserted there)
     * @param doctorID ID of the doctor.
     * @param name String variable.
     * @param surname String variable.
     * @param email String variable.
     * @param doctorSpecialty DoctorSpecialty variable.
     * @param gender Gender variable.
     */
    public Doctor(int doctorID, String name, String surname, String email, DoctorSpecialty doctorSpecialty, Gender gender)
            throws InvalidInputException{
        this(doctorID, name, surname, email, doctorSpecialty, gender, AccountStatus.PENDING_APPROVAL);
    }

    // Getters

    public int getDoctorID() {
        return doctorID;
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

    public DoctorSpecialty getDoctorSpecialty() {
        return doctorSpecialty;
    }

    public Gender getGender() {
        return gender;
    }

    public AccountStatus getStatus() {
        return status;
    }

    // Setters

    public void setStatus(AccountStatus status) {
        this.status = status;
    }
}
