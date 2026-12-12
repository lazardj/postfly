package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

/**
 * An SQL error reaches the code as an exception and is not logged on the way. PostgreSQL's error
 * text can hold the values of the row that caused the error, which do not belong in a log.
 */
@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class SqlErrorLoggingTests {

    @Autowired private TestData data;

    @Test
    void refusedRowIsNotLogged(CapturedOutput output) {
        data.source("slug-that-is-taken");

        assertThatThrownBy(() -> data.source("slug-that-is-taken"))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(output.getAll())
                .doesNotContain("slug-that-is-taken")
                .doesNotContain("sources_slug_key")
                .doesNotContain("SQLState");
    }
}
