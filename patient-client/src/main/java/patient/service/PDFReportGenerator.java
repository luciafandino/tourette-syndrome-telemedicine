package patient.service;

import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import patient.model.MonitoringSession;
import patient.model.Patient;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import patient.model.SignsAndSymptoms;


import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.List;

/**
 * This class is in charge of generating the PDF files of the monitoring session the user has selected.
 * This class, for this purpose, uses the Apache PDFBox library.
 */
public class PDFReportGenerator {
    private static final Color PRIMARY_BLUE = new Color(11, 60, 93);   // Deep navy
    private static final Color ACCENT_BLUE = new Color(29, 138, 201);  // Bright teal-blue



    /**
     * Method that generates a PDF file containing the patient's data and the selected monitoring sessions.
     * @param patient the logged-in patient.
     * @param sessionsToBeExportedAsPDF list of the monitoring sessions selected by the user to export.
     * @param outputFile the file path where the generated PDF file will be saved.
     * @param signsAndSymptomsToBeExportedAsPDF list that contains the questionnaires answered by the patient and associated
     *                                          to the MonitoringSession objects that are intended to be exported as a PDF file.
     * @throws IOException if any error occurs while writing content or saving the file.
     */
    public static void generateReportsPDF(Patient patient, List<MonitoringSession> sessionsToBeExportedAsPDF,
                                          List<SignsAndSymptoms> signsAndSymptomsToBeExportedAsPDF, File outputFile) throws IOException {
        // We create a new PDF Document container that is closed using try-with-resources to prevent memory leaks
        try(PDDocument document = new PDDocument()) {
            // We crate a blank page and add it to the document
            PDPage page = new PDPage();
            document.addPage(page);

            PDRectangle logoBox = page.getMediaBox();
            float pageWidth = logoBox.getWidth();


            // Now, we open a ContentStream to write elements in the created page
            PDPageContentStream contentStream = new PDPageContentStream(document, page);
            try {
                //LOGO
                setLogo(contentStream, document, pageWidth);

                // HEADER
                setHeader(contentStream);

                // PATIENT'S DATA
                setPatientData(contentStream, patient, pageWidth);

                // SESSIONS DATA. Returns the active stream, which may belong to a newly added page
                contentStream = setSessionsData(document, contentStream, sessionsToBeExportedAsPDF, signsAndSymptomsToBeExportedAsPDF, pageWidth);
            } finally{
                if (contentStream != null) {
                    contentStream.close();
                }
            }
            // Save the document to the user's chosen file destination
            document.save(outputFile);
        }
    }

    /**
     * Method in charge of setting the logo in the PDF document
     * @param contentStream ContentStream instance to write elements
     * @param document PDF document container created and where we want to place things
     * @param pageWidth width of the created logo box
     * @throws IOException is any of the used ContentStream's methods fail
     */
    private static void setLogo(PDPageContentStream contentStream, PDDocument document, float pageWidth) throws IOException {
        // LOGO
        try {
            URL logoUrl = PDFReportGenerator.class.getResource("/TicTrack_Logo.png");
            //File logoFile = new File(logoPath);

            if (logoUrl != null) {
                // We read the bytes directly from the URL stream
                byte[] imageBytes = logoUrl.openStream().readAllBytes();
                PDImageXObject logoImage = PDImageXObject.createFromByteArray(document, imageBytes, "TicTrack_Logo");

                // Define desired logo dimensions on the PDF page
                float logoWidth = 220;
                float logoHeight = 190;
                // Calculate X coordinate to center the logo horizontally: (PageWidth - LogoWidth) / 2
                float logoX = (pageWidth - logoWidth) / 2;
                float logoY = 580; // Near the top edge

                contentStream.drawImage(logoImage, logoX, logoY, logoWidth, logoHeight);
            } else{
                // We print an error message if the logo was not found in the specified resource
                System.err.println("Logo resource not found in classpath: /TicTrack_Logo.png");
            }
        } catch (Exception e) {
            // Fallback or skip if logo file is missing during mock testing
            System.err.println("Logo image could not be loaded: " + e.getMessage());
        }
    }

    /**
     * Method in charge of setting the header of the generated PDF file.
     * @param contentStream ContentStream instance to write elements.
     * @throws IOException if any of the contentStream used methods fail.
     */
    private static void setHeader(PDPageContentStream contentStream) throws IOException {
        /*
                We include beginText() and endText() blocks because, in PDFBox, text must always be wrapped with these blocks.
        */
        contentStream.beginText();

        contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 18);
        contentStream.setNonStrokingColor(PRIMARY_BLUE); // App color applied

        // Center-align the text
        // x=50 (left margin), y=750 (near the top of the page)
        contentStream.newLineAtOffset(50, 550);
        contentStream.showText("TicTrack - Patient Medical Reports");
        contentStream.endText();
    }

    /**
     * Method in charge of including the patient's personal data in the PDF file
     * @param contentStream object of contentStream to write elements.
     * @throws IOException if any of the contentStream used methods fail.
     */
    private static void setPatientData(PDPageContentStream contentStream, Patient patient, float pageWidth) throws IOException {
        // Section header and divider line
        contentStream.beginText();
        contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 12);
        contentStream.setNonStrokingColor(PRIMARY_BLUE);
        contentStream.newLineAtOffset(50, 510);
        contentStream.showText("Patient's Data");
        contentStream.endText();

        contentStream.setStrokingColor(PRIMARY_BLUE);
        contentStream.setLineWidth(1f);
        contentStream.moveTo(50, 500); // starting point of the separator line
        contentStream.lineTo(pageWidth - 50, 500); // end point of the line
        contentStream.stroke();

        // Patient data
        contentStream.beginText();
        contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
        contentStream.newLineAtOffset(50, 480);
        contentStream.showText("Patient Name: " + patient.getName() + " " + patient.getSurname());

        contentStream.newLineAtOffset(0, -15);
        contentStream.showText("Email: " + patient.getEmail() + " | Phone: " + patient.getPhoneNumber());
        contentStream.endText();
    }

    /**
     * Method in charge of looping through and including the selected monitoring sessions in the PDF file.
     *
     * @param contentStream object of contentStream to write elements.
     * @param sessions list of the monitoring sessions selected by the user.
     * @throws IOException if any of the contentStream used methods fail.
     * @return PDPageContentStream
     */
    private static PDPageContentStream setSessionsData(PDDocument document, PDPageContentStream contentStream, List<MonitoringSession> sessions, List<SignsAndSymptoms> questionnaires, float pageWidth) throws IOException {
        // First, we check the list of sessions is not empty
        if (sessions == null || sessions.isEmpty()) {
            contentStream.beginText();
            contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE), 10);
            contentStream.newLineAtOffset(50, 420);
            contentStream.showText("No monitoring sessions selected for export.");
            contentStream.endText();
            return contentStream;
        }

        // Starting vertical tracking coordinate for the first session row
        float yPosition = 420;
        int sessionCounter = 1;

        for (MonitoringSession session : sessions) {
            // Page boundary check on the vertical axis
            if (yPosition < 140) {
                // Add new page logic for long lists
                contentStream.close();
                PDPage newPage = new PDPage();
                document.addPage(newPage);
                contentStream = new PDPageContentStream(document, newPage);
                yPosition = 740;
            }

            // Session section header and line divider
            contentStream.beginText();
            contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 12);
            contentStream.setNonStrokingColor(PRIMARY_BLUE);
            contentStream.newLineAtOffset(50, yPosition);
            contentStream.showText("Session " + sessionCounter);
            contentStream.endText();

            contentStream.setStrokingColor(PRIMARY_BLUE);
            contentStream.setLineWidth(0.75f);
            contentStream.moveTo(50, yPosition - 7);
            contentStream.lineTo(pageWidth - 50, yPosition - 7);
            contentStream.stroke();

            // Session details
            contentStream.beginText();
            contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
            contentStream.setStrokingColor(ACCENT_BLUE);

            contentStream.newLineAtOffset(50, yPosition-25);
            contentStream.showText("Session ID: " + session.getMonitoringSessionID() +
                    " | Date: " + session.getStartTime().toLocalDate() +
                    " | Time: " + session.getStartTime().getHour() + ":" + session.getStartTime().getMinute() + " - " + session.getEndTime().getHour() + ":" + session.getEndTime().getMinute());

            contentStream.newLineAtOffset(0, -14);
            contentStream.showText("State: " + session.getMonitoringState() +
                    " | Signals Measured: " + session.getSignalMeasured());
            contentStream.endText();

            // We find the matching SignsAndSymptoms from the list using the ID
            SignsAndSymptoms questionnaire = findSymptomsForSession(session, questionnaires);

            contentStream.beginText();
            contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD), 10);
            contentStream.setNonStrokingColor(ACCENT_BLUE);
            contentStream.newLineAtOffset(50, yPosition - 56);
            contentStream.showText("Associated Signs & Symptoms:");

            if (questionnaire != null) {
                contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 9.5f);
                contentStream.setNonStrokingColor(Color.DARK_GRAY);

                contentStream.newLineAtOffset(10, -14);
                contentStream.showText(
                        "Motor Tics: " + formatBoolean(questionnaire.getHasMotorTics()) +
                                " | Vocal Tics: " + formatBoolean(questionnaire.getHasVocalTics()) +
                                " | Tic Severity: " + questionnaire.getTicSeverityLevel()
                );

                contentStream.newLineAtOffset(0, -13);
                contentStream.showText(
                        "Muscle Tension: " + formatBoolean(questionnaire.getHasMuscleTension()) +
                                " | Premonitory Urge: " + formatBoolean(questionnaire.getHasPremonitoryUrge())
                );
                contentStream.newLineAtOffset(0, -13);
                contentStream.showText(
                        "Stress Level: " + questionnaire.getStressLevel() +
                                " | Fatigue Level: " + questionnaire.getFatigueLevel() +
                                " | Daily-Life Interference: " + questionnaire.getDailyLifeInterferenceLevel()
                );

                // Drop down further for the next session entry block --> separates the monitoring sessions in the vertical axis
                yPosition -= 120;
            } else {
                contentStream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE), 9.5f);
                contentStream.setNonStrokingColor(Color.GRAY);
                contentStream.newLineAtOffset(10, -14);
                contentStream.showText("No signs and symptoms questionnaire recorded for this session.");
                // Drop down further for the next session entry block --> separates the monitoring sessions in the vertical axis
                yPosition -= 92;
            }
            contentStream.endText();
            sessionCounter++;
        }
        return contentStream;
    }

    /**
     * Finds the SignsAndSymptoms object in the list whose ID matches the session's signsAndSymptomsID.
     * @param session MonitoringSession object that contains the monitoring session whose questionnaire we ant to identify.
     * @param signsAndSymptomsList list that contains objects of SignsAndSymptoms associated to the patient in question.
     */
    private static SignsAndSymptoms findSymptomsForSession(MonitoringSession session, List<SignsAndSymptoms> signsAndSymptomsList) {
        // If the list of questionnaires or the ID of the associated questionnaire to the monitoring session object in question are null, then we return null
        if (signsAndSymptomsList == null || session.getSignsAndSymptomsID() == null) {
            return null;
        }
        // For each that iterates through the list of SignsAndSymptoms objects and check if the ID coincides with the one store within the MonitoringSession received
        for (SignsAndSymptoms symptom : signsAndSymptomsList) {
            if (symptom != null && session.getSignsAndSymptomsID().equals(symptom.getSignsAndSymptomsID())) {
                return symptom; // we return the questionnaire associated to the session received as parameter
            }
        }
        return null;
    }

    private static String formatBoolean(Boolean value) {
        if (value == null) {
            return "N/A";
        }
        return value ? "Yes" : "No";
    }
}
