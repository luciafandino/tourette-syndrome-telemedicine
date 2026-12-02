package server;


import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;
import server.exceptions.InvalidInputException;

/**
 * Checks every value that arrives from the network before it reaches the database
 * <p>
 * The GUI already checks the fields, but the server checks them again: a server must never
 * trust what arrives through the network (anyone can send lines with the ConsoleTestClient).
 * It is shared by AuthenticationService (registration) and PatientService (profile update),
 * so a rule such as "valid e-mail" is written only once.
 * <p>
 * Every method throws {@link InvalidInputException} naming the wrong field, so the user can be told exactly what to fix.
 */
public final class InputValidator {

    // TODO MAKE SURE THAT THIS INPUT VALIDATIONS GO ALONG WHAT WAS ESTABLISHED IN THE GUI

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,30}"); // For username: numbers, letters, dash, from 3 to 30 characters
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"); //must have an @, text and dot
    private static final Pattern PHONE = Pattern.compile("\\+?[0-9 ]{6,20}"); //permits usage of  a + and numbers
    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_NAME_LENGTH = 50;
    private static final LocalDate OLDEST_BIRTH_DATE = LocalDate.of(1900, 1, 1);

    private InputValidator() {
        //Utility class only static methods
    }

    public static void checkUsername(String username) throws InvalidInputException {
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new InvalidInputException("username", "3-30 characters: letters, digits, '.', '_' or '-'");
        }
    }

    public static void checkPassword(String field, String password) throws InvalidInputException {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new InvalidInputException(field, "must have at least " + MIN_PASSWORD_LENGTH + " characters");
        }
    }

    /** @return the name without spaces at the beginning or the end */
    public static String checkName(String field, String value) throws InvalidInputException {
        if (isBlank(value)) {
            throw new InvalidInputException(field, "is required");
        }
        if (value.trim().length() > MAX_NAME_LENGTH) {
            throw new InvalidInputException(field, "must have at most " + MAX_NAME_LENGTH + " characters");
        }
        return value.trim();
    }

    /** @return the e-mail without spaces at the beginning or the end */
    public static String checkEmail(String email) throws InvalidInputException {
        if (email == null || !EMAIL.matcher(email.trim()).matches()) {
            throw new InvalidInputException("email", "is not a valid e-mail address");
        }
        return email.trim();
    }

    /** @return null if the phone was left empty (it is optional), otherwise the trimmed phone */
    public static String checkOptionalPhone(String phone) throws InvalidInputException {
        if (isBlank(phone)) {
            return null;
        }
        if (!PHONE.matcher(phone.trim()).matches()) {
            throw new InvalidInputException("phone", "must have 6-20 digits (spaces and a leading + allowed)");
        }
        return phone.trim();
    }

    /** Empty means "not given" (null); otherwise it must be a real date in yyyy-MM-dd, not in the future. */
    public static LocalDate parseOptionalBirthDate(String text) throws InvalidInputException {
        if (isBlank(text)) {
            return null;
        }
        try {
            LocalDate date = LocalDate.parse(text.trim()); // format yyyy-MM-dd
            if (date.isAfter(LocalDate.now()) || date.isBefore(OLDEST_BIRTH_DATE)) {
                throw new InvalidInputException("dateOfBirth", "must be between 1900-01-01 and today");
            }
            return date;
        } catch (DateTimeParseException e) {
            throw new InvalidInputException("dateOfBirth", "must use the format yyyy-MM-dd, e.g. 2004-03-15");
        }
    }

    /**
     * Converts text such as "FEMALE" into the matching enum constant.
     * Generic method, it works for Gender, DoctorSpecialty or any other enum.
     * No need to do duplicates codes for Enum
     */
    public static <E extends Enum<E>> E parseEnum(Class<E> type, String text, String field)
            throws InvalidInputException {
        if (!isBlank(text)) {
            for (E constant : type.getEnumConstants()) {
                if (constant.name().equalsIgnoreCase(text.trim())) {
                    return constant;
                }
            }
        }
        throw new InvalidInputException(field, "is not a valid value");
    }

    public static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
