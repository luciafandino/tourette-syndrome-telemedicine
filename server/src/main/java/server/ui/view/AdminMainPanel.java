package server.ui.view;

import server.exceptions.InvalidInputException;
import server.model.Doctor;
import server.model.User;
import server.model.enums.AccountStatus;
import server.infrastructure.network.ClientHandler;
import server.infrastructure.logging.ServerLog;
import server.ui.controller.AdminController;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.Arrays;
import java.util.List;

/**
 * Dashboard of the server administrator. It shows:
 * <ul>
 *     <li>the state of the server (running or stopped), its port and the addresses the clients must use;</li>
 *     <li>the connected clients, refreshed every second;</li>
 *     <li>the doctors, with a button to approve the ones waiting for approval;</li>
 *     <li>the activity log of the server (the same lines as the console).</li>
 * </ul>
 */
public class AdminMainPanel extends JPanel {

    // Define the colors
    private final Color PRIMARY_BLUE = new Color(11, 60, 93);   // Deep navy
    private final Color ACCENT_BLUE = new Color(29, 138, 201);  // Bright teal-blue
    private final Color BG_COLOR = new Color(245, 247, 250);    // Soft gray-blue
    private final Color GREEN = new Color(46, 160, 67);
    private final Color RED = new Color(218, 54, 51);
    private final Color BORDER_GRAY = new Color(220, 225, 230);
    private static final int MAX_LOG_CHARACTERS = 200_000; // the log area keeps only the last lines

    // Components of the panel
    private JLabel usernameValueLabel;
    private JLabel statusValueLabel;
    private JLabel portValueLabel;
    private JLabel addressesValueLabel;
    private JLabel connectedValueLabel;
    private JButton logOutButton;
    private JButton settingsButton;
    private JButton startServer;
    private JButton stopServer;
    private JButton approveDoctorButton;
    private JButton refreshDoctorsButton;
    private JButton addTestDoctorsButton;
    private DefaultTableModel clientsTableModel;
    private DefaultTableModel doctorsTableModel;
    private JTable doctorsTable;
    private JTextArea logArea;

    private final AdminController adminController;
    private final User admin;
    private final Timer refreshTimer; // javax.swing.Timer: it runs its action in the Swing thread every second

    public AdminMainPanel(AdminController adminController, User admin) {
        this.adminController = adminController;
        this.admin = admin;

        setLayout(new BorderLayout(0, 15));
        setBackground(BG_COLOR);
        // We add an empty invisible margin around the edges of the panel with 15 pixel spacing from the top, bottom, left and right of the frame
        setBorder(BorderFactory.createEmptyBorder(15, 15, 15, 15));

        // Set the header panel (logo + title + logout button)
        setHeaderPanel();

        /*
        Set the main content area: left sidebar (with account data, server data and settings button) and the
        workspace (start & stop server buttons + tabs with patients, doctors and log).
         */
        JPanel mainPanel = new JPanel(new BorderLayout(15, 0));
        mainPanel.setBackground(BG_COLOR);
        createAccountSidebarPanel(mainPanel);
        createWorkspacePanel(mainPanel);
        add(mainPanel, BorderLayout.CENTER);

        // Set the listeners
        setUpListeners();

        // Every line of ServerLog is also written in the "Activity log" tab. ServerLog calls this from the client
        // threads, and Swing components can only be changed in the Swing thread: that is why we use invokeLater
        ServerLog.setListener(line -> SwingUtilities.invokeLater(() -> appendToLog(line)));

        refreshTimer = new Timer(1000, e -> refreshServerState());
        refreshAddresses();
        refreshServerState();
        refreshDoctors();
    }

    /** Starts refreshing the state every second (when the dashboard is shown) */
    public void startRefreshing() {
        refreshAddresses();
        refreshServerState();
        refreshDoctors();
        refreshTimer.start();
    }

    /** Stops the refreshing (when the administrator logs out or the program ends) */
    public void stopRefreshing() {
        refreshTimer.stop();
    }

    private void setHeaderPanel() {
        JPanel headerPanel = new JPanel(new BorderLayout());
        headerPanel.setBackground(Color.WHITE);
        // We are creating a thin, gray-blue (color 220, 225, 230) border around the edge of the panel
        // Also, we create an inner border with 10 pixel spacing with the top/bottom and 15 with the left/right.
        headerPanel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(BORDER_GRAY),
                BorderFactory.createEmptyBorder(10, 15, 10, 15)));

        // Label
        JLabel logoLabel = new JLabel();
        try {
            // Load logo from resources
            ImageIcon originalIcon = new ImageIcon(getClass().getResource("/TicTrack_Logo.png"));
            // Scale logo down
            Image scaledImage = originalIcon.getImage().getScaledInstance(220, -1, Image.SCALE_SMOOTH);
            logoLabel.setIcon(new ImageIcon(scaledImage));
        } catch (Exception e) {
            // Fallback text if logo file isn't found yet
            logoLabel.setText(" [ TicTrack Logo ] ");
            logoLabel.setFont(new Font("Arial", Font.BOLD, 16));
            logoLabel.setForeground(PRIMARY_BLUE);
        }
        headerPanel.add(logoLabel, BorderLayout.WEST);

        JLabel titleLabel = new JLabel("ADMIN DASHBOARD", SwingConstants.CENTER);
        titleLabel.setFont(new Font("Arial", Font.BOLD, 24));
        titleLabel.setForeground(PRIMARY_BLUE);
        headerPanel.add(titleLabel, BorderLayout.CENTER);

        // Log Out button (plain text: some Windows fonts cannot draw the symbol we had before)
        logOutButton = createColoredButton("Log out", PRIMARY_BLUE, 16);
        logOutButton.setPreferredSize(new Dimension(130, 42));
        // GridBagLayout keeps the button at its own size (directly in BorderLayout.EAST it would be as tall as the header)
        JPanel logOutHolder = new JPanel(new GridBagLayout());
        logOutHolder.setBackground(Color.WHITE);
        logOutHolder.add(logOutButton);
        headerPanel.add(logOutHolder, BorderLayout.EAST);

        add(headerPanel, BorderLayout.NORTH); // We add the panel with the logo, title and logout button to the top of the panel.
    }

    private void createAccountSidebarPanel(JPanel mainPanel) {
        JPanel accountSidebarPanel = new JPanel();
        accountSidebarPanel.setLayout(new BoxLayout(accountSidebarPanel, BoxLayout.Y_AXIS));
        accountSidebarPanel.setBackground(Color.WHITE);
        accountSidebarPanel.setPreferredSize(new Dimension(230, 0));
        // In the previous line we set the width of the panel as fixed (230) and a variable height for the panel (0)!!
        accountSidebarPanel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(BORDER_GRAY),
                BorderFactory.createEmptyBorder(15, 15, 15, 15)));

        addSectionTitle(accountSidebarPanel, "My account");
        usernameValueLabel = addProfileField(accountSidebarPanel, "Username: ", admin != null ? admin.getUsername() : AdminController.ADMIN_USERNAME);
        accountSidebarPanel.add(Box.createVerticalStrut(10));
        settingsButton = new JButton("Change password");
        settingsButton.setFont(new Font("Arial", Font.BOLD, 13));
        settingsButton.setAlignmentX(Component.LEFT_ALIGNMENT);
        accountSidebarPanel.add(settingsButton);

        accountSidebarPanel.add(Box.createVerticalStrut(25));
        addSectionTitle(accountSidebarPanel, "Server");
        statusValueLabel = addProfileField(accountSidebarPanel, "Status: ", "");
        statusValueLabel.setFont(new Font("Arial", Font.BOLD, 14));
        accountSidebarPanel.add(Box.createVerticalStrut(8));
        portValueLabel = addProfileField(accountSidebarPanel, "Port: ", "");
        accountSidebarPanel.add(Box.createVerticalStrut(8));
        connectedValueLabel = addProfileField(accountSidebarPanel, "Connected clients: ", "");
        accountSidebarPanel.add(Box.createVerticalStrut(8));
        addressesValueLabel = addProfileField(accountSidebarPanel, "Clients connect to: ", "");

        mainPanel.add(accountSidebarPanel, BorderLayout.WEST);
    }

    private void addSectionTitle(JPanel panel, String text) {
        JLabel title = new JLabel(text);
        title.setFont(new Font("Arial", Font.BOLD, 16));
        title.setForeground(PRIMARY_BLUE);
        title.setAlignmentX(Component.LEFT_ALIGNMENT); // we align the title towards the left
        panel.add(title);
        panel.add(Box.createVerticalStrut(12)); // rigid invisible space between the title and the data
    }

    private JLabel addProfileField(JPanel panel, String labelText, String value) {
        JLabel label = new JLabel(labelText);
        label.setFont(new Font("Arial", Font.BOLD, 12));
        label.setForeground(new Color(100, 110, 120));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(label);

        JLabel valueLabel = new JLabel(value);
        valueLabel.setFont(new Font("Arial", Font.PLAIN, 13));
        valueLabel.setForeground(PRIMARY_BLUE);
        valueLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(valueLabel);
        return valueLabel;
    }

    private void createWorkspacePanel(JPanel mainPanel) {
        JPanel workspacePanel = new JPanel(new BorderLayout(0, 10));
        workspacePanel.setBackground(BG_COLOR);

        // Row with the two big buttons (same size, 25 px gap)
        JPanel buttonRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 25, 12));
        buttonRow.setBackground(Color.WHITE);
        buttonRow.setBorder(BorderFactory.createLineBorder(BORDER_GRAY));
        Dimension buttonSize = new Dimension(180, 50);

        // Button 1 of main workspace: Start the server
        startServer = createColoredButton("Start server", GREEN, 16);
        startServer.setPreferredSize(buttonSize); // manually set the size of the button
        buttonRow.add(startServer);

        // Button 2 of main workspace: Stop the server (asks for the password)
        stopServer = createColoredButton("Stop server", RED, 16);
        stopServer.setPreferredSize(buttonSize);
        buttonRow.add(stopServer);
        workspacePanel.add(buttonRow, BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(new Font("Arial", Font.BOLD, 13));
        tabs.addTab("Connected clients", createClientsTab());
        tabs.addTab("Doctors", createDoctorsTab());
        tabs.addTab("Activity log", createLogTab());
        workspacePanel.add(tabs, BorderLayout.CENTER);

        mainPanel.add(workspacePanel, BorderLayout.CENTER);
    }

    private JComponent createClientsTab() {
        clientsTableModel = new ReadOnlyTableModel(new String[]{"Client", "Address (IP:port)", "Logged-in user"});
        JTable clientsTable = new JTable(clientsTableModel);
        styleTable(clientsTable);
        return new JScrollPane(clientsTable);
    }

    private JComponent createDoctorsTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setBackground(Color.WHITE);
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        doctorsTableModel = new ReadOnlyTableModel(new String[]{"ID", "Name", "Specialty", "Email", "Account status"});
        doctorsTable = new JTable(doctorsTableModel);
        doctorsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        styleTable(doctorsTable);
        panel.add(new JScrollPane(doctorsTable), BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        buttons.setBackground(Color.WHITE);
        approveDoctorButton = createColoredButton("Approve selected doctor", ACCENT_BLUE, 13);
        refreshDoctorsButton = new JButton("Refresh");
        addTestDoctorsButton = new JButton("Add 2 test doctors");
        buttons.add(approveDoctorButton);
        buttons.add(refreshDoctorsButton);
        buttons.add(addTestDoctorsButton);
        panel.add(buttons, BorderLayout.SOUTH);
        return panel;
    }

    private JComponent createLogTab() {
        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        return new JScrollPane(logArea);
    }

    private void setUpListeners() {
        ActionListener listener = new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                Object source = e.getSource();
                if (source == settingsButton) {
                    showChangePasswordDialog();
                } else if (source == logOutButton) {
                    adminController.logout(); // the server keeps running for the patients
                } else if (source == startServer) {
                    adminController.startServer();
                    refreshServerState();
                } else if (source == stopServer) {
                    adminController.requestStopServer(); // asks for the password (and a confirmation if patients are connected)
                    refreshServerState();
                } else if (source == approveDoctorButton) {
                    approveSelectedDoctor();
                } else if (source == refreshDoctorsButton) {
                    refreshDoctors();
                } else if (source == addTestDoctorsButton) {
                    JOptionPane.showMessageDialog(AdminMainPanel.this, adminController.addTestDoctors(),
                            "Test doctors", JOptionPane.INFORMATION_MESSAGE);
                    refreshDoctors();
                }
            }
        };
        settingsButton.addActionListener(listener);
        logOutButton.addActionListener(listener);
        startServer.addActionListener(listener);
        stopServer.addActionListener(listener);
        approveDoctorButton.addActionListener(listener);
        refreshDoctorsButton.addActionListener(listener);
        addTestDoctorsButton.addActionListener(listener);
    }

    /** Called every second by the timer: state of the server and connected clients */
    private void refreshServerState() {
        boolean running = adminController.isServerRunning();
        statusValueLabel.setText(running ? "RUNNING (TLS 1.3)" : "STOPPED");
        statusValueLabel.setForeground(running ? GREEN : RED);
        portValueLabel.setText(String.valueOf(adminController.getPort()));
        startServer.setEnabled(!running);
        stopServer.setEnabled(running);

        List<ClientHandler> clients = adminController.getConnectedClients();
        connectedValueLabel.setText(String.valueOf(clients.size()));
        clientsTableModel.setRowCount(0); // empty the table and fill it again
        for (ClientHandler client : clients) {
            Integer patientID = client.getLoggedInPatientID();
            Integer doctorID = client.getLoggedInDoctorID(); // the doctor application uses the same server
            String user = (patientID != null) ? "patient " + patientID
                    : (doctorID != null) ? "doctor " + doctorID : "not logged in";
            clientsTableModel.addRow(new Object[]{client.getClientName(), client.getRemoteAddress(), user});
        }
    }

    /** The network addresses do not change every second, so they are read only when the dashboard is shown */
    private void refreshAddresses() {
        StringBuilder html = new StringBuilder("<html>localhost (this computer)");
        for (String address : adminController.getServerAddresses()) {
            html.append("<br>").append(address); // JLabel understands simple HTML: <br> is a new line
        }
        addressesValueLabel.setText(html.append("</html>").toString());
    }

    /** Reads the doctors again from the database */
    private void refreshDoctors() {
        try {
            doctorsTableModel.setRowCount(0);
            for (Doctor doctor : adminController.getDoctors()) {
                doctorsTableModel.addRow(new Object[]{doctor.getDoctorID(), doctor.getName() + " " + doctor.getSurname(),
                        doctor.getDoctorSpecialty(), doctor.getEmail(), doctor.getStatus()});
            }
        } catch (RuntimeException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "Doctors", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void approveSelectedDoctor() {
        int row = doctorsTable.getSelectedRow();
        if (row < 0) {
            JOptionPane.showMessageDialog(this, "Select a doctor in the table first.", "Doctors", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        int doctorID = (Integer) doctorsTableModel.getValueAt(row, 0);
        if (doctorsTableModel.getValueAt(row, 4) != AccountStatus.PENDING_APPROVAL) {
            JOptionPane.showMessageDialog(this, "This doctor is not waiting for approval.", "Doctors", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        boolean approved = adminController.approveDoctor(doctorID);
        JOptionPane.showMessageDialog(this, approved ? "Doctor " + doctorID + " approved." : "The doctor could not be approved.",
                "Doctors", approved ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.ERROR_MESSAGE);
        refreshDoctors();
    }

    /** "Change password" button: current password, new password and repeat */
    private void showChangePasswordDialog() {
        JPasswordField currentField = new JPasswordField(15);
        JPasswordField newField = new JPasswordField(15);
        JPasswordField repeatField = new JPasswordField(15);
        Object[] content = {"Current password:", currentField, "New password (at least 8 characters):", newField,
                "Repeat the new password:", repeatField};
        int option = JOptionPane.showConfirmDialog(this, content, "Change administrator password",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (option != JOptionPane.OK_OPTION) {
            return;
        }
        char[] current = currentField.getPassword();
        char[] newPassword = newField.getPassword();
        char[] repeated = repeatField.getPassword();
        try {
            adminController.changeAdminPassword(current, newPassword, repeated);
            JOptionPane.showMessageDialog(this, "The password was changed.", "Change password", JOptionPane.INFORMATION_MESSAGE);
        } catch (InvalidInputException | RuntimeException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "Change password", JOptionPane.ERROR_MESSAGE);
        } finally {
            Arrays.fill(current, '\0');
            Arrays.fill(newPassword, '\0');
            Arrays.fill(repeated, '\0');
        }
    }

    private void appendToLog(String line) {
        logArea.append(line + "\n");
        if (logArea.getDocument().getLength() > MAX_LOG_CHARACTERS) {
            logArea.replaceRange("", 0, logArea.getDocument().getLength() - MAX_LOG_CHARACTERS); // remove the oldest lines
        }
        logArea.setCaretPosition(logArea.getDocument().getLength()); // scroll to the last line
    }

    private JButton createColoredButton(String text, Color background, int fontSize) {
        JButton button = new JButton(text);
        button.setFont(new Font("Arial", Font.BOLD, fontSize));
        button.setForeground(Color.WHITE);
        button.setBackground(background);
        button.setFocusPainted(false); // avoids a focus figure to be drawn around the button's label when it is clicked
        button.setBorderPainted(false); // hides the default button border that Swing sets
        button.setOpaque(true); // to paint every button's pixel
        return button;
    }

    private void styleTable(JTable table) {
        table.setFont(new Font("Arial", Font.PLAIN, 13));
        table.setRowHeight(24);
        table.getTableHeader().setFont(new Font("Arial", Font.BOLD, 13));
        table.setFillsViewportHeight(true);
    }

    /** Table model whose cells cannot be edited by double click */
    private static class ReadOnlyTableModel extends DefaultTableModel {
        ReadOnlyTableModel(String[] columns) {
            super(columns, 0);
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    }
}