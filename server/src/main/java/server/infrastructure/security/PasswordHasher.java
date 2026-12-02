package server.infrastructure.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Turns passwords into salted PBKDF2 hashes, so they are never stored in plain text
 *
 * <p>
 * How it works:
 * <ul>
 *   <li>A random <b>salt</b> (16 bytes) is created for every user. Two users with the same
 *       password get different hashes, and precomputed tables of common passwords are useless.</li>
 *   <li><b>PBKDF2WithHmacSHA256</b> repeats the hash 600,000 times. That makes each guess slow for an
 *       attacker who steals the database, while one login still takes well under a second.</li>
 *   <li>MD5 is NOT used: they are so fast that billions of guesses per second are possible.</li>
 * </ul>
 * Everything comes with Java (javax.crypto): no extra library is needed.
 */
public final class PasswordHasher {

    // cryptographic algorithm
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int ITERATIONS = 600_000;
    private static final int KEY_LENGTH_BITS = 256;
    private static final int SALT_BYTES = 16;

    // SecureRandom (not Random): its numbers cannot be predicted, so teh attacker canot predict the salt
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {
        // Utility class: only static methods
    }

    //Generates the salt for the new user
    /** @return a new random salt, encoded as Base64 text so it can be stored in the database */
    public static String newSalt() {
        byte[] salt = new byte[SALT_BYTES];
        // add the array random bytes
        RANDOM.nextBytes(salt);
        return Base64.getEncoder().encodeToString(salt);
    }

    /**
     * @param password the password typed by the user
     * @param salt     the user's salt (Base64), from {@link #newSalt()}
     * @return the PBKDF2 hash, encoded as Base64 text
     */
    public static String hash(String password, String salt) {
        //configure the specification of the hash: the password, teh salt, the iterations and the length
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), Base64.getDecoder().decode(salt),
                ITERATIONS, KEY_LENGTH_BITS);
        try {
            // generates the hash following the specs
            byte[] hash = SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
            //convert it into text to save it in the database
            return Base64.getEncoder().encodeToString(hash);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 is not available in this Java runtime", e);
        } finally {
            //important step: delete the original password from the RAM of the server
            spec.clearPassword(); // remove the password from memory as soon as possible
        }
    }

    /**
     * Checks a typed password against the stored hash.
     *
     * @return true if the password is correct
     */
    public static boolean matches(String password, String salt, String expectedHash) {
        //using the introduced password with the saved salt of the ddbb we pass it into bytes
        byte[] actual = Base64.getDecoder().decode(hash(password, salt));
        //we decode the expected hash from the database into bytes
        byte[] expected = Base64.getDecoder().decode(expectedHash);

        //we compare both arrays using MessageDigest.isEqual() to avoid timing attacks
        //so the attacker cannot guest with timing how many bytes are correct
        return MessageDigest.isEqual(actual, expected);
    }
}
