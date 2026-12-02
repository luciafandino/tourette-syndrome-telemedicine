package org.tourette.server.security;

import org.junit.jupiter.api.Test;
import server.infrastructure.security.PasswordHasher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests of the password hashing
 */
class PasswordHasherTest {

    @Test
    void samePasswordAndSaltGiveTheSameHash() {
        String salt = PasswordHasher.newSalt();

        assertEquals(PasswordHasher.hash("secret123", salt), PasswordHasher.hash("secret123", salt));
    }

    @Test
    void differentSaltsGiveDifferentHashesForTheSamePassword() {
        String first = PasswordHasher.hash("secret123", PasswordHasher.newSalt());
        String second = PasswordHasher.hash("secret123", PasswordHasher.newSalt());

        // Two users with the same password do not get the same stored value
        assertNotEquals(first, second);
    }

    @Test
    void theHashDoesNotContainThePassword() {
        String hash = PasswordHasher.hash("secret123", PasswordHasher.newSalt());

        assertFalse(hash.contains("secret123"));
    }

    @Test
    void matchesAcceptsTheRightPasswordAndRejectsAWrongOne() {
        String salt = PasswordHasher.newSalt();
        String stored = PasswordHasher.hash("secret123", salt);

        assertTrue(PasswordHasher.matches("secret123", salt, stored));
        assertFalse(PasswordHasher.matches("Secret123", salt, stored));
    }
}
