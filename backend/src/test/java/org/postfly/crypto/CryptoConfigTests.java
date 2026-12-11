package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.support.SpringFactoriesLoader;

class CryptoConfigTests {

    private static final String KEY = "cG9zdGZseS10ZXN0LWtleS1ub3QtZm9yLXByb2QhISE=";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(CryptoConfig.class);

    @Test
    void createsTheCipherFromTheConfiguredKey() {
        runner.withPropertyValues("postfly.encryption-key=" + KEY)
                .run(context -> {
                    SecretCipher cipher = context.getBean(SecretCipher.class);
                    assertThat(cipher.decryptToString(cipher.encrypt("s3cret")))
                            .isEqualTo("s3cret");
                });
    }

    @Test
    void startupFailsWithoutAKey() {
        runner.run(context ->
                assertThat(context)
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(InvalidEncryptionKeyException.class)
                        .hasMessage("POSTFLY_ENCRYPTION_KEY is not set."));
    }

    @Test
    void startupFailsWithAnInvalidKey() {
        runner.withPropertyValues("postfly.encryption-key=too-short")
                .run(context ->
                        assertThat(context)
                                .getFailure()
                                .rootCause()
                                .isInstanceOf(InvalidEncryptionKeyException.class)
                                .hasMessage("POSTFLY_ENCRYPTION_KEY is not valid Base64."));
    }

    @Test
    void startupFailureSaysHowToFixIt() {
        runner.run(context -> {
            FailureAnalysis analysis =
                    new InvalidEncryptionKeyFailureAnalyzer().analyze(context.getStartupFailure());

            assertThat(analysis.getDescription()).isEqualTo("POSTFLY_ENCRYPTION_KEY is not set.");
            assertThat(analysis.getAction())
                    .contains("Set POSTFLY_ENCRYPTION_KEY")
                    .contains("openssl rand -base64 32");
        });
    }

    @Test
    void failureAnalyzerIsRegistered() {
        // Some of Spring Boot's own analyzers need constructor arguments; skip those.
        List<FailureAnalyzer> analyzers =
                SpringFactoriesLoader.forDefaultResourceLocation()
                        .load(FailureAnalyzer.class, (type, implementation, failure) -> {});

        assertThat(analyzers).hasAtLeastOneElementOfType(InvalidEncryptionKeyFailureAnalyzer.class);
    }
}
