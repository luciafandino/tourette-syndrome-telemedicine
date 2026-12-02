package server.service;

import server.exceptions.InvalidInputException;
import server.exceptions.StorageException;
import server.infrastructure.logging.ServerLog;
import server.infrastructure.security.PasswordHasher;
import server.infrastructure.serverJDBC.DoctorManagerJDBC;
import server.infrastructure.serverJDBC.UserManagerJDBC;
import server.model.Doctor;
import server.model.User;
import server.model.enums.Role;

import java.util.List;

/**
 * This class is responsible for handling administrator accounts, password management and doctor approval.
 */
public class AdminService {

    public static final String ADMIN_USERNAME = "admin";

    private final UserManagerJDBC userManager;
    private final DoctorManagerJDBC doctorManager;
    private final AuthenticationService authenticationService;

    /**
     * Constructor for the AdminService class that initialises the managers for those tables involved in actions handled by this class.
     * @param userManager UserManagerJDBC object.
     * @param doctorManager DoctorManagerJDBC object.
     * @param authenticationService AuthenticationService object.
     */
    public AdminService(UserManagerJDBC userManager, DoctorManagerJDBC doctorManager, AuthenticationService authenticationService) {
        this.userManager = userManager;
        this.doctorManager = doctorManager;
        this.authenticationService = authenticationService;
    }

    // Administrator account

    /** @return true if the "admin" account already exists in the database */
    public boolean adminAccountExists() {
        try {
            return userManager.getUserByUsername(ADMIN_USERNAME) != null;
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot read the users of the database", e);
        }
    }

    /**
     * First start: creates the "admin" account. The password is hashed by AuthenticationService.registerUser.
     * @throws InvalidInputException if the two passwords are different or the password is too short
     */
    public void createAdminAccount(char[] password, char[] repeatedPassword) throws InvalidInputException {
        String first = new String(password);
        if (!first.equals(new String(repeatedPassword))) {
            throw new InvalidInputException("password", "the two passwords are different");
        }
        if (first.length() < 8) {
            throw new InvalidInputException("password", "it must have at least 8 characters");
        }
        if (adminAccountExists()) {
            throw new IllegalStateException("The administrator account already exists");
        }
        authenticationService.registerUser(new User(ADMIN_USERNAME, first, Role.ADMIN));
        ServerLog.info("Administrator account created");
    }


    /**
     * Logs the administrator in, shows the dashboard and starts the server (patients can connect right away).
     * @return null if the password is wrong or the User if the password is right
     */
    public User login(char[] password) {
        if (!checkAdminPassword(password)) {
            ServerLog.error("Wrong administrator password in the admin window");
            return null;
        }
        try {
            User admin = userManager.getUserByUsername(ADMIN_USERNAME);
            ServerLog.info("Administrator logged in");
            return admin;
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot read the administrator account", e);
        }
    }

    /** @return true if the password is the one of the "admin" account (checked against its PBKDF2 hash) */
    public boolean checkAdminPassword(char[] password) {
        try {
            User admin = userManager.getUserByUsernameAndPassword(ADMIN_USERNAME, new String(password));
            return admin != null && admin.getRole() == Role.ADMIN;
        } catch (StorageException e) {
            ServerLog.error("Cannot check the administrator password: " + e.getMessage());
            return false;
        }
    }

    /**
     * Changes the administrator password (the "Change password" button of the dashboard).
     * @throws InvalidInputException if the current password is wrong, or the new one is too short or not repeated well
     */
    public void changeAdminPassword(char[] currentPassword, char[] newPassword, char[] repeatedPassword) throws InvalidInputException {
        if (!checkAdminPassword(currentPassword)) {
            throw new InvalidInputException("current password", "it is not correct");
        }
        String first = new String(newPassword);
        if (first.length() < 8) {
            throw new InvalidInputException("password", "it must have at least 8 characters");
        }
        if (!first.equals(new String(repeatedPassword))) {
            throw new InvalidInputException("new password", "the two passwords are different");
        }
        try {
            User admin = userManager.getUserByUsername(ADMIN_USERNAME);
            String salt = PasswordHasher.newSalt(); // a new salt every time the password changes
            userManager.updatePassword(admin.getUserID(), PasswordHasher.hash(first, salt), salt);
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot save the new password", e);
        }
        ServerLog.info("Administrator password changed");
    }

    // Doctors (the administrator approves the doctor accounts)

    /** @return all the doctors with their account status */
    public List<Doctor> getDoctors() {
        try {
            return doctorManager.getListOfDoctors();
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot read the doctors", e);
        }
    }

    /**
     * Approves a doctor account that is waiting (PENDING_APPROVAL). Only approved doctors appear in GET_DOCTORS.
     * @return false if that doctor does not exist or was not waiting for approval
     */
    public boolean approveDoctor(int doctorID) {
        try {
            boolean approved = doctorManager.updateAccountStatusOfDoctor(doctorID);
            if (approved) {
                ServerLog.info("Doctor " + doctorID + " approved by the administrator");
            }
            return approved;
        } catch (StorageException e) {
            throw new IllegalStateException("Cannot approve the doctor", e);
        }
    }
}
