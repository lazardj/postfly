package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EncryptedValueTests {

    @Test
    void valuesWithTheSameBytesAreEqual() {
        EncryptedValue value = new EncryptedValue(new byte[] {1, 2, 3});

        assertThat(value)
                .isEqualTo(new EncryptedValue(new byte[] {1, 2, 3}))
                .hasSameHashCodeAs(new EncryptedValue(new byte[] {1, 2, 3}))
                .isNotEqualTo(new EncryptedValue(new byte[] {1, 2, 4}));
    }

    @Test
    void cannotBeChangedThroughTheArrays() {
        byte[] source = {1, 2, 3};
        EncryptedValue value = new EncryptedValue(source);

        source[0] = 9;
        value.bytes()[1] = 9;

        assertThat(value.bytes()).containsExactly(1, 2, 3);
    }

    @Test
    void toStringShowsOnlyTheSize() {
        assertThat(new EncryptedValue(new byte[] {104, 105, 33}))
                .hasToString("EncryptedValue[3 bytes]");
    }
}
