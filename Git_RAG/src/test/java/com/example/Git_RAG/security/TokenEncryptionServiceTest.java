package com.example.Git_RAG.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenEncryptionServiceTest {

    private static final String TEST_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    @Test
    void encryptAndDecryptRoundTripProducesOriginalTokenWithUniqueCiphertext() {
        TokenEncryptionService service = new TokenEncryptionService(TEST_KEY);
        String rawToken = "gho_exampleAccessToken123456";

        String encryptedOne = service.encrypt(rawToken);
        String encryptedTwo = service.encrypt(rawToken);

        assertNotEquals(rawToken, encryptedOne);
        assertNotEquals(encryptedOne, encryptedTwo);
        assertTrue(encryptedOne.startsWith("v1:"));
        assertEquals(rawToken, service.decrypt(encryptedOne));
        assertEquals(rawToken, service.decrypt(encryptedTwo));
    }

    @Test
    void invalidKeySizeIsRejected() {
        assertThrows(IllegalStateException.class, () -> new TokenEncryptionService("c2hvcnQ="));
    }

    @Test
    void tamperedCiphertextFailsDecryption() {
        TokenEncryptionService service = new TokenEncryptionService(TEST_KEY);
        String encrypted = service.encrypt("gho_secretToken");
        String tampered = encrypted.substring(0, encrypted.length() - 2) + "AA";

        assertThrows(IllegalStateException.class, () -> service.decrypt(tampered));
    }
}
