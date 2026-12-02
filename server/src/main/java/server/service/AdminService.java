package server.service;

import server.infrastructure.serverJDBC.DoctorManagerJDBC;
import server.infrastructure.serverJDBC.PatientManagerJDBC;
import server.infrastructure.serverJDBC.UserManagerJDBC;

/**
 * This class is responsible for handling administrator accounts, password management and doctor approval.
 */
public class AdminService {
    /*
    TODO

    adminAccountExists()
    createAdminAccount()
    loginAdmin()
    changeAdminPassword()
    getDoctors()
    approveDoctor()
     */

    private final UserManagerJDBC userManager;
    private final DoctorManagerJDBC doctorManager;
    private final PatientManagerJDBC patientManager;

    /**
     * Constructor for the AdminService class that initialises the managers for those tables involved in actions handled by this class.
     * @param userManager UserManagerJDBC object.
     * @param doctorManager DoctorManagerJDBC object.
     * @param patientManager PatientManagerJDBC object.
     */
    public AdminService(UserManagerJDBC userManager, DoctorManagerJDBC doctorManager, PatientManagerJDBC patientManager){
        this.userManager = userManager;
        this.doctorManager = doctorManager;
        this.patientManager = patientManager;
    }
}
