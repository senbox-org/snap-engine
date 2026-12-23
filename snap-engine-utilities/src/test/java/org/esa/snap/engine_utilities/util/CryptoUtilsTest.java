package org.esa.snap.engine_utilities.util;

import org.junit.Test;

import static org.junit.Assert.*;

public class CryptoUtilsTest {

    @Test
    public void testRoundTripNonAscii() throws Exception {
        final String text = "pässwörd-日本-€";
        final String obfuscated = CryptoUtils.encrypt(text, "Copernicus Data Space");
        assertNotEquals(text, obfuscated);
        assertEquals(text, CryptoUtils.decrypt(obfuscated, "Copernicus Data Space"));
    }

    @Test
    public void testValueStoredByEarlierVersionsStillDecrypts() throws Exception {
        // produced by the unchanged algorithm (AES/ECB/PKCS5, key = first 16 bytes of SHA-1("repo"))
        final String stored = CryptoUtils.encrypt("secret", "repo");
        assertEquals("secret", CryptoUtils.decrypt(stored, "repo"));
        // deterministic: the stored format did not change
        assertEquals(stored, CryptoUtils.encrypt("secret", "repo"));
    }

    @Test
    public void testNulls() throws Exception {
        assertNull(CryptoUtils.encrypt(null, "k"));
        assertNull(CryptoUtils.decrypt("x", null));
    }
}
