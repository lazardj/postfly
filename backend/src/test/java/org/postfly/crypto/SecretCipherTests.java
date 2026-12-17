package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class SecretCipherTests {

    private static final String SECRET = "whsec_correct-horse-battery-staple";

    private final SecretKey key = key(1);
    private final SecretCipher cipher = new SecretCipher(key);

    @Test
    void roundTripsStrings() {
        String plaintext = "pässwörd ✓ 秘密";

        assertThat(cipher.decryptToString(cipher.encrypt(plaintext))).isEqualTo(plaintext);
    }

    @Test
    void roundTripsBytesThatAreNotText() {
        byte[] plaintext = {0, (byte) 0xff, (byte) 0xfe, 0, '\n', (byte) 0xc3};

        assertThat(cipher.decrypt(cipher.encrypt(plaintext))).isEqualTo(plaintext);
    }

    @Test
    void roundTripsAnEmptyValue() {
        assertThat(cipher.decrypt(cipher.encrypt(new byte[0]))).isEmpty();
    }

    @Test
    void roundTripsALargeValue() {
        byte[] plaintext = new byte[256 * 1024];
        Arrays.fill(plaintext, (byte) 7);

        assertThat(cipher.decrypt(cipher.encrypt(plaintext))).isEqualTo(plaintext);
    }

    @Test
    void roundTripsThroughStoredBytes() {
        byte[] stored = cipher.encrypt(SECRET).bytes();

        assertThat(cipher.decryptToString(new EncryptedValue(stored))).isEqualTo(SECRET);
    }

    /** Decrypts with plain JDK calls, following only the documented layout. */
    @Test
    void usesTheDocumentedLayout() throws Exception {
        byte[] plaintext = SECRET.getBytes(StandardCharsets.UTF_8);

        byte[] stored = cipher.encrypt(plaintext).bytes();

        assertThat(stored).hasSize(1 + 12 + plaintext.length + 16);
        assertThat(stored[0]).as("version").isEqualTo((byte) 1);
        Cipher jdk = Cipher.getInstance("AES/GCM/NoPadding");
        jdk.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, stored, 1, 12));
        jdk.updateAAD(new byte[] {1});
        assertThat(jdk.doFinal(stored, 13, stored.length - 13)).isEqualTo(plaintext);
    }

    @Test
    void encryptingTheSameValueTwiceGivesDifferentBytes() {
        assertThat(cipher.encrypt(SECRET)).isNotEqualTo(cipher.encrypt(SECRET));
    }

    @Test
    void encryptedBytesDoNotContainThePlaintext() {
        String stored = new String(cipher.encrypt(SECRET).bytes(), StandardCharsets.ISO_8859_1);

        assertThat(stored).doesNotContain(SECRET).doesNotContain("whsec");
    }

    @Test
    void changingAnyByteFailsDecryption() {
        byte[] stored = cipher.encrypt(SECRET).bytes();

        for (int i = 0; i < stored.length; i++) {
            byte[] tampered = stored.clone();
            tampered[i] ^= 0x01;
            assertThatThrownBy(() -> cipher.decrypt(new EncryptedValue(tampered)))
                    .as("byte %d changed", i)
                    .isInstanceOf(DecryptionException.class);
        }
    }

    @Test
    void cuttingTheValueShortFailsDecryption() {
        byte[] stored = cipher.encrypt(SECRET).bytes();

        for (int length = 0; length < stored.length; length++) {
            byte[] truncated = Arrays.copyOf(stored, length);
            assertThatThrownBy(() -> cipher.decrypt(new EncryptedValue(truncated)))
                    .as("cut to %d bytes", length)
                    .isInstanceOf(DecryptionException.class);
        }
    }

    @Test
    void appendingBytesFailsDecryption() {
        byte[] stored = cipher.encrypt(SECRET).bytes();
        byte[] extended = Arrays.copyOf(stored, stored.length + 1);

        assertThatThrownBy(() -> cipher.decrypt(new EncryptedValue(extended)))
                .isInstanceOf(DecryptionException.class);
    }

    @Test
    void wrongKeyFailsDecryption() {
        EncryptedValue encrypted = cipher.encrypt(SECRET);
        SecretCipher other = new SecretCipher(key(2));

        assertThatThrownBy(() -> other.decrypt(encrypted))
                .isInstanceOf(DecryptionException.class)
                .hasMessageContaining("encrypted with another encryption key");
    }

    @Test
    void unknownVersionFailsDecryption() {
        byte[] stored = cipher.encrypt(SECRET).bytes();
        stored[0] = 2;

        assertThatThrownBy(() -> cipher.decrypt(new EncryptedValue(stored)))
                .isInstanceOf(DecryptionException.class)
                .hasMessageContaining("unknown format version: 2");
    }

    @Test
    void failuresDoNotRevealTheSecretOrCarryACause() {
        EncryptedValue encrypted = cipher.encrypt(SECRET);
        SecretCipher other = new SecretCipher(key(2));

        assertThatThrownBy(() -> other.decrypt(encrypted))
                .hasNoCause()
                .message()
                .doesNotContain(SECRET);
    }

    @Test
    void worksFromManyThreadsAtOnce() throws Exception {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 500; i++) {
                String plaintext = "secret-" + i;
                results.add(
                        executor.submit(() -> cipher.decryptToString(cipher.encrypt(plaintext))));
            }
            for (int i = 0; i < results.size(); i++) {
                assertThat(results.get(i).get()).isEqualTo("secret-" + i);
            }
        }
    }

    private static SecretKey key(int fill) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) fill);
        return new SecretKeySpec(bytes, "AES");
    }
}
