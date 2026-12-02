package server.infrastructure.logging;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

/**
 * Writes the activity of the server in the console with the time in front, for example:
 * {@code [10:15:02] Client 1 connected from /127.0.0.1:53211}.
 * The server has several threads (one per client), and println() is synchronized, so the lines never mix.
 * Passwords and signal values are never written here.
 * <p>
 * The admin window can also receive every line (setListener), to show it in its "Activity log" tab.
 */
public final class ServerLog {

    // Always hh:mm:ss (LocalTime.toString() would write "12:01" when the seconds are 0)
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    // Who else receives the lines (the admin window), or null if nobody. volatile: it is read by all the client threads
    private static volatile Consumer<String> listener = null;

    private ServerLog() {
        // Utility class: only static methods
    }

    /** Normal activity: clients connecting, requests answered... */
    public static void info(String message) {
        String line = "[" + LocalTime.now().format(TIME) + "] " + message;
        System.out.println(line);
        sendToListener(line);
    }

    /** Problems: errors returned to clients, database errors... (IntelliJ shows them in red) */
    public static void error(String message) {
        String line = "[" + LocalTime.now().format(TIME) + "] " + message;
        System.err.println(line);
        sendToListener("ERROR " + line);
    }

    /**
     * @param newListener receives every new line (for example, the admin window), or null to stop sending them.
     *                    It is called from the client threads, so a Swing listener must use SwingUtilities.invokeLater.
     */
    public static void setListener(Consumer<String> newListener) {
        listener = newListener;
    }

    private static void sendToListener(String line) {
        Consumer<String> current = listener; // local copy: another thread could set it to null meanwhile
        if (current != null) {
            current.accept(line);
        }
    }
}
