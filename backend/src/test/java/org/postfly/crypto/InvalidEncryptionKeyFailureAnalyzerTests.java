package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.io.support.SpringFactoriesLoader;

class InvalidEncryptionKeyFailureAnalyzerTests {

    @Test
    void startThatIsRefusedSaysWhatHappenedAndWhatToDo() {
        InvalidEncryptionKeyException refusal =
                new InvalidEncryptionKeyException("This is wrong.", "Do that about it.");
        // As Spring reports it: wrapped in the failure of the bean that needed the key.
        Throwable failure = new BeanCreationException("secretCipher", "Failed.", refusal);

        FailureAnalysis analysis = new InvalidEncryptionKeyFailureAnalyzer().analyze(failure);

        assertThat(analysis.getDescription()).isEqualTo("This is wrong.");
        assertThat(analysis.getAction()).isEqualTo("Do that about it.");
        assertThat(analysis.getCause()).isSameAs(refusal);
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
