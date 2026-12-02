<p align="center">
  <img src="doctor-client/src/main/resources/TicTrack_Logo.png" alt="TicTrack Logo" width="220"/>
</p>

# TicTrack — Tourette Syndrome Telemonitoring Application

**TicTrack** is a Java-based client–server telemonitoring application designed to support remote clinical follow-up for patients with Tourette syndrome. Patients record daily signs and symptoms questionnaires alongside ECG and/or EMG physiological signals from home using BITalino, while doctors review assigned patients' clinical records and recordings, and hospital administrators manage server operations and doctor account approvals.

## Authors
* Abril Maitena Betti
* Carlo Bottini Morcillo
* Lucía Fandiño Gómez

---

## Project Architecture

The repository is organized into three main modules communicating over TCP sockets (TLS 1.3) using a newline-delimited JSON protocol:

| Module | Entry Point(s)                                           | Description                                                                                                                                                                                                                                                                         |
| :--- |:---------------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`server`** | `AdminApp` (GUI) | Central multi-threaded server listening on port `9000`. Handles authentication, request routing, SQLite database persistence, physiological recording storage, and administrator controls (starting/stopping the server, viewing connected clients, and approving doctor accounts). |
| **`patient-client`** | `PatientApp` (GUI)                                       | Desktop Swing application for patients to register, log in, update account settings, submit signs and symptoms questionnaires, acquire 10-minute ECG/EMG sessions via BITalino (60,000 frames at 100 Hz), export PDF reports, and select or view their assigned doctor.             |
| **`doctor-client`** | `DoctorApp` (GUI)                                        | Desktop Swing application for doctors to register (pending administrator approval), log in, browse assigned patients, inspect ECG/EMG signals and pre-monitoring questionnaires, and save clinical comments.                                                                        |

---

## Prerequisites

* **Java Development Kit (JDK):** Java 21 or 22
* **IDE:** IntelliJ IDEA or terminal build tools
* **Hardware (optional for signal acquisition):** BITalino device for ECG/EMG recording

---

## Getting Started

### 1. Clone the Repository
```
git clone [https://github.com/abrilbetti/tourette-syndrome-telemedicine.git](https://github.com/abrilbetti/tourette-syndrome-telemedicine.git)
cd tourette-syndrome-telemedicine
```

### 2. Start the Server
 Start the server before launching the patient or doctor applications. Run AdminApp to see the Admin's GUI (Graphical User Interface)

### 3. Start the Client Applications
 - Start patient-client -> PatientApp for registering as a patient.
 - Start doctor-client -> DoctorApp for registering as a doctor.

## Documentation
### 1. Manuals
* [Patient Manual](docs/TicTrack-PatientManual.pdf)
* [Doctor Manual](docs/TicTrack-DoctorManual.pdf)
* [Admin Manual](docs/TicTrack-AdminManual.pdf)

### 2. Decisions Made
* [Design Decisions Document](docs/Design-Decisions-Document.pdf)
* [Signals, Identifiers and Administrator Security](docs/Signals,%20identifiers%20and%20administrator%20security.pdf)

### 3. Protocol
* [Generic Protocol Flow](docs/Protocols/ProtocolGeneric.png)
* [Patient Registration Protocol](docs/Protocols/ProtocolPatientRegistration.png)
* [Patient Chooses Doctor Protocol](docs/Protocols/ProtocolPatientChoosesDoctor.png)
* [Doctor Account Protocol](docs/Protocols/ProtocolDoctorAccount.png)
* [Server Stopped by Admin Protocol](docs/Protocols/ProtocolServerStoppedByAdmin.png)

### 4. UMLs
* [Domain Model UML](docs/UMLs/UMLmodel.png)
* [Exceptions UML](docs/UMLs/UMLexceptions.png)
* [Server UML](docs/UMLs/UMLserver.png)
* [Patient Client UML](docs/UMLs/UMLpatient.png)
* [Doctor Client UML](docs/UMLs/UMLdoctor.png)

### 5. E-R Diagrams
* [Entity-Relationship Diagram](docs/ER_diagram.png)

### 6. Use Cases
* [Patient Use Cases](docs/UseCases/usecasePatient.png)
* [Doctor Use Cases](docs/UseCases/usecaseDoctor.png)
* [Admin Use Cases](docs/UseCases/usecaseAdmin.png)