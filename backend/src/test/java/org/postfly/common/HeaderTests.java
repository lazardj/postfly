package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HeaderTests {

    @Test
    void toStringLeavesOutTheValue() {
        Header header = new Header("Authorization", "Bearer tok_s3cret");

        assertThat(header.toString()).isEqualTo("Header[Authorization]").doesNotContain("tok_");
    }

    @Test
    void headersAreEqualByNameAndValue() {
        assertThat(new Header("X-A", "1"))
                .isEqualTo(new Header("X-A", "1"))
                .isNotEqualTo(new Header("x-a", "1"))
                .isNotEqualTo(new Header("X-A", "2"));
    }
}
