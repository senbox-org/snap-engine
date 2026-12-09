package org.esa.snap.engine_utilities.util;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.spec.SecretKeySpec;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;

/**
 * Reversible <b>obfuscation</b> of short strings (AES/ECB with a key derived from a caller-supplied string).
 * <p>
 * This is not encryption in any security sense: anyone who knows the {@code secretKey} string can recover the text,
 * and the product library passes the repository name, which is stored next to the obfuscated value. It only keeps
 * passwords from being readable at a glance; the file holding them must be protected by its file-system permissions.
 * (Kept as is so that values stored by earlier SNAP versions stay readable.)
 * <p>
 * Created by jcoravu on 27/1/2020.
 */
public class CryptoUtils {

    private static final String TRANSFORMATION = "AES/ECB/PKCS5Padding";

    private CryptoUtils() {
    }

    public static String encrypt(String textToEncrypt, String secretKey)
            throws UnsupportedEncodingException, NoSuchAlgorithmException, BadPaddingException, IllegalBlockSizeException, NoSuchPaddingException, InvalidKeyException {

        if (textToEncrypt != null && secretKey != null) {
            SecretKeySpec e = createKey(secretKey);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, e);
            return Base64.getEncoder().encodeToString(cipher.doFinal(textToEncrypt.getBytes(StandardCharsets.UTF_8)));
        }
        return null;
    }

    public static String decrypt(String textToDecrypt, String secretKey)
            throws UnsupportedEncodingException, NoSuchAlgorithmException, BadPaddingException, IllegalBlockSizeException, NoSuchPaddingException, InvalidKeyException {

        if (textToDecrypt != null && secretKey != null) {
            SecretKeySpec e = createKey(secretKey);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, e);
            // encrypt() encodes as UTF-8, so decode as UTF-8 (not the platform charset)
            return new String(cipher.doFinal(Base64.getDecoder().decode(textToDecrypt)), StandardCharsets.UTF_8);
        } else {
            return null;
        }
    }

    private static SecretKeySpec createKey(String secretKey) throws UnsupportedEncodingException, NoSuchAlgorithmException {
        byte[] e = secretKey.getBytes(StandardCharsets.UTF_8);
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        e = sha.digest(e);
        e = Arrays.copyOf(e, 16);
        return new SecretKeySpec(e, "AES");
    }
}
