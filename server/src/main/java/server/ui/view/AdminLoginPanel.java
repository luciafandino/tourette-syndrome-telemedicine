package server.ui.view;

import server.exceptions.InvalidInputException;
import server.service.AdminService;
import server.ui.controller.AdminController;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;

/**
 * Login screen of the server administrator. It has two modes:
 * - First start (there is no administrator account yet): the administrator chooses the password twice.
 * - Normal start: the administrator writes the password to open the dashboard.
 * After a correct login the dashboard opens and the server starts accepting patients.
 */
public class AdminLoginPanel extends JPanel {

    // Same colors as the rest of TicTrack
    private final Color PRIMARY_BLUE = new Color(11, 60, 93);   // Deep navy
    private final Color ACCENT_BLUE = new Color(29, 138, 201);  // Bright teal-blue
    private final Color BG_COLOR = new Color(245, 247, 250);    // Soft gray-blue
    private final Color ERROR_RED = new Color(190, 40, 40);

    private final AdminController adminController;
    private final boolean firstStart;

    private JPasswordField passwordField;
    private JPasswordField repeatPasswordField; // only used on the first start
    private JLabel errorLabel;
    private JButton actionButton;

    /**
     * @param adminController controller that checks or creates the password
     * @param firstStart      true if the administrator account does not exist yet
     */
    public AdminLoginPanel(AdminController adminController, boolean firstStart) {
        this.adminController = adminController;
        this.firstStart = firstStart;

        setLayout(new GridBagLayout()); // GridBagLayout without constraints centers the card in the window
        setBackground(BG_COLOR);
        add(createCard());
    }

    /** White card in the center with the logo, the fields and the button */
    private JPanel createCard() {
        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(Color.WHITE);
        card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(220, 225, 230)),
                BorderFactory.createEmptyBorder(25, 35, 25, 35)));

        JLabel logoLabel = new JLabel();
        try {
            ImageIcon originalIcon = new ImageIcon(getClass().getResource("/TicTrack_Logo.png"));
            Image scaledImage = originalIcon.getImage().getScaledInstance(260, -1, Image.SCALE_SMOOTH);
            logoLabel.setIcon(new ImageIcon(scaledImage));
        } catch (Exception e) {
            logoLabel.setText("TicTrack");
            logoLabel.setFont(new Font("Arial", Font.BOLD, 28));
            logoLabel.setForeground(PRIMARY_BLUE);
        }
        addCentered(card, logoLabel);
        card.add(Box.createVerticalStrut(10));

        JLabel titleLabel = new JLabel("Hospital server - Administrator");
        titleLabel.setFont(new Font("Arial", Font.BOLD, 20));
        titleLabel.setForeground(PRIMARY_BLUE);
        addCentered(card, titleLabel);
        card.add(Box.createVerticalStrut(15));

        if (firstStart) {
            // JLabel understands simple HTML: this is the easiest way to have a text in several lines
            JLabel infoLabel = new JLabel("<html><div style='width:300px;text-align:center'>"
                    + "<b>First start:</b> there is no administrator account yet. Choose the administrator password "
                    + "(at least 8 characters). You will need it to stop the server.</div></html>");
            infoLabel.setFont(new Font("Arial", Font.PLAIN, 12));
            infoLabel.setForeground(new Color(85, 85, 85));
            addCentered(card, infoLabel);
            card.add(Box.createVerticalStrut(15));
        }

        addFieldLabel(card, "Username");
        JTextField usernameField = new JTextField(AdminService.ADMIN_USERNAME);
        usernameField.setEditable(false); // there is only one administrator account
        styleField(usernameField);
        card.add(usernameField);
        card.add(Box.createVerticalStrut(10));

        addFieldLabel(card, firstStart ? "New password" : "Password");
        passwordField = new JPasswordField();
        styleField(passwordField);
        card.add(passwordField);

        if (firstStart) {
            card.add(Box.createVerticalStrut(10));
            addFieldLabel(card, "Repeat the password");
            repeatPasswordField = new JPasswordField();
            styleField(repeatPasswordField);
            card.add(repeatPasswordField);
        }

        card.add(Box.createVerticalStrut(8));
        errorLabel = new JLabel(" "); // a space keeps the height of the label when there is no error
        errorLabel.setFont(new Font("Arial", Font.BOLD, 12));
        errorLabel.setForeground(ERROR_RED);
        addCentered(card, errorLabel);
        card.add(Box.createVerticalStrut(8));

        actionButton = new JButton(firstStart ? "Create administrator and start" : "Log in");
        actionButton.setFont(new Font("Arial", Font.BOLD, 14));
        actionButton.setForeground(Color.WHITE);
        actionButton.setBackground(ACCENT_BLUE);
        actionButton.setFocusPainted(false);
        actionButton.setBorderPainted(false);
        actionButton.setOpaque(true);
        actionButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        actionButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        actionButton.addActionListener(e -> onActionButton());
        card.add(actionButton);

        // Pressing Enter in a password field is the same as clicking the button
        passwordField.addActionListener(e -> actionButton.doClick());
        if (repeatPasswordField != null) {
            repeatPasswordField.addActionListener(e -> actionButton.doClick());
        }
        return card;
    }

    /** What the button does: create the administrator (first start) or log in */
    private void onActionButton() {
        char[] password = passwordField.getPassword();
        try {
            if (firstStart) {
                char[] repeated = repeatPasswordField.getPassword();
                try {
                    adminController.getAdminService().createAdminAccount(password, repeated);
                } finally {
                    Arrays.fill(repeated, '\0');
                }
            }
            // If the returned user by the login method of AdminService is null, we inform the user that the password is incorrect
            if (adminController.getAdminService().login(password).equals(null)) {
                showError("Wrong password");
                passwordField.setText("");
                passwordField.requestFocusInWindow();
            }
        } catch (InvalidInputException e) {
            showError(e.getMessage());
        } catch (RuntimeException e) {
            showError("Error: " + e.getMessage());
        } finally {
            Arrays.fill(password, '\0'); // we do not keep the password in memory longer than needed
        }
    }

    private void showError(String message) {
        errorLabel.setText(message);
    }

    private void addFieldLabel(JPanel card, String text) {
        JLabel label = new JLabel(text);
        label.setFont(new Font("Arial", Font.BOLD, 12));
        label.setForeground(new Color(100, 110, 120));
        label.setAlignmentX(Component.CENTER_ALIGNMENT);
        card.add(label);
        card.add(Box.createVerticalStrut(4));
    }

    private void styleField(JTextField field) {
        field.setFont(new Font("Arial", Font.PLAIN, 14));
        field.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        field.setPreferredSize(new Dimension(300, 32));
        field.setAlignmentX(Component.CENTER_ALIGNMENT);
    }

    private void addCentered(JPanel card, JComponent component) {
        component.setAlignmentX(Component.CENTER_ALIGNMENT);
        card.add(component);
    }
}
