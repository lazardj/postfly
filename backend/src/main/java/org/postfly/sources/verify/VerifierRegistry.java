package org.postfly.sources.verify;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Every {@link SignatureVerifier} in the application, by name. */
@Component
public class VerifierRegistry {

    private final Map<String, SignatureVerifier> verifiers;

    public VerifierRegistry(List<SignatureVerifier> verifiers) {
        Map<String, SignatureVerifier> byName = new HashMap<>();
        for (SignatureVerifier verifier : verifiers) {
            SignatureVerifier existing = byName.put(verifier.name(), verifier);
            if (existing != null) {
                throw new IllegalStateException(
                        "Two verifiers are named \"%s\": %s and %s"
                                .formatted(
                                        verifier.name(),
                                        existing.getClass().getName(),
                                        verifier.getClass().getName()));
            }
        }
        this.verifiers = Map.copyOf(byName);
    }

    public Optional<SignatureVerifier> find(String name) {
        return Optional.ofNullable(name).map(verifiers::get);
    }

    /** The names a source's {@code verifier} field may have. */
    public Set<String> names() {
        return verifiers.keySet();
    }
}
