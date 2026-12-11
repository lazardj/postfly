package org.postfly.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Encrypts the secrets Postfly stores (signing secrets, destination headers) with AES-256-GCM.
 *
 * <p>An encrypted value is laid out as:
 *
 * <pre>
 * version (1 byte) | nonce (12 bytes) | ciphertext and tag (plaintext length + 16 bytes)
 * </pre>
 *
 * <p>The version is {@code 1}. Every value gets a fresh random nonce, so encrypting the same secret
 * twice gives different bytes. The version byte is authenticated together with the ciphertext (as
 * additional authenticated data), so no part of a stored value can be changed without decryption
 * failing.
 *
 * <p>Instances are safe to use from many threads.
 */
public final class SecretCipher {

    private static final byte VERSION = 1;
    private static final int VERSION_BYTES = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int HEADER_BYTES = VERSION_BYTES + NONCE_BYTES;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public SecretCipher(SecretKey key) {
        this.key = key;
    }

    public EncryptedValue encrypt(byte[] plaintext) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(new byte[] {VERSION});
            byte[] sealed = cipher.doFinal(plaintext);
            return new EncryptedValue(
                    ByteBuffer.allocate(HEADER_BYTES + sealed.length)
                            .put(VERSION)
                            .put(nonce)
                            .put(sealed)
                            .array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-256-GCM encryption is not available", e);
        }
    }

    /** Encrypts the UTF-8 bytes of a string. */
    public EncryptedValue encrypt(String plaintext) {
        return encrypt(plaintext.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @throws DecryptionException if the value was changed or cut short, has an unknown version, or
     *     was encrypted with a different key
     */
    public byte[] decrypt(EncryptedValue value) {
        byte[] bytes = value.bytes();
        if (bytes.length < HEADER_BYTES + TAG_BITS / 8) {
            throw new DecryptionException("The encrypted value is too short to be valid.");
        }
        if (bytes[0] != VERSION) {
            throw new DecryptionException(
                    "The encrypted value has an unknown format version: " + bytes[0] + ".");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    key,
                    new GCMParameterSpec(TAG_BITS, bytes, VERSION_BYTES, NONCE_BYTES));
            cipher.updateAAD(bytes, 0, VERSION_BYTES);
            return cipher.doFinal(bytes, HEADER_BYTES, bytes.length - HEADER_BYTES);
        } catch (AEADBadTagException e) {
            throw new DecryptionException(
                    "The encrypted value could not be decrypted. Either it was changed, or it was"
                            + " encrypted with a different "
                            + EncryptionKey.VARIABLE
                            + ".");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-256-GCM decryption is not available", e);
        }
    }

    /** Decrypts a value that was encrypted from a string. */
    public String decryptToString(EncryptedValue value) {
        return new String(decrypt(value), StandardCharsets.UTF_8);
    }
}
