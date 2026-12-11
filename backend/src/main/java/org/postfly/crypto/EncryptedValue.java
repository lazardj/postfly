package org.postfly.crypto;

import java.util.Arrays;

/**
 * A value encrypted by {@link SecretCipher}, in the form it is stored in the database.
 *
 * <p>Code that keeps secrets passes this type around instead of the plain value, and decrypts it
 * only where the secret is used. It is safe to log: {@link #toString()} shows the size only.
 */
public final class EncryptedValue {

    private final byte[] bytes;

    /**
     * Wraps bytes that {@link SecretCipher} produced, for example when they are read back from the
     * database.
     */
    public EncryptedValue(byte[] bytes) {
        this.bytes = bytes.clone();
    }

    /** The bytes to store. */
    public byte[] bytes() {
        return bytes.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof EncryptedValue that && Arrays.equals(bytes, that.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return "EncryptedValue[" + bytes.length + " bytes]";
    }
}
