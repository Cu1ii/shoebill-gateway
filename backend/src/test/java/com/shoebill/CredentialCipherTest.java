package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shoebill.supplier.internal.crypto.CredentialCipher;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class CredentialCipherTest {

    private static final String KEY_32 = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());

    @Test
    void encryptDecryptRoundTripAndRandomIv() {
        CredentialCipher cipher = new CredentialCipher(KEY_32);
        String secret = "sk-test-secret-value-12345";
        String ct1 = cipher.encrypt(secret);
        String ct2 = cipher.encrypt(secret);

        assertTrue(ct1.startsWith(CredentialCipher.VERSION_PREFIX));
        assertNotEquals(ct1, ct2, "Each encryption must use a fresh random IV");
        assertEquals(secret, cipher.decrypt(ct1));
        assertEquals(secret, cipher.decrypt(ct2));
    }

    @Test
    void tamperedCiphertextFailsDecryption() {
        CredentialCipher cipher = new CredentialCipher(KEY_32);
        String ct = cipher.encrypt("oauth-access-token-abc");
        char last = ct.charAt(ct.length() - 1);
        String tampered = ct.substring(0, ct.length() - 1) + (last == 'A' ? 'B' : 'A');
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(tampered));
    }

    @Test
    void plaintextMigrationPrefixDecryptedAndFlagged() {
        CredentialCipher cipher = new CredentialCipher(KEY_32);
        String migrated = CredentialCipher.PLAINTEXT_MIGRATION_PREFIX + "legacy-key-999";
        assertTrue(cipher.needsEncryption(migrated));
        assertEquals("legacy-key-999", cipher.decrypt(migrated));
    }
}
