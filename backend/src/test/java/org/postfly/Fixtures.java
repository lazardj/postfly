package org.postfly;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/** Reads the files in {@code src/test/resources/fixtures}. */
public final class Fixtures {

    private Fixtures() {}

    /**
     * The exact bytes of a fixture file. Signature fixtures are bodies as a provider sent them, so
     * the files must not be reformatted and must not get a newline at the end.
     *
     * @param path the path below {@code fixtures/}, for example {@code github/ping.json}
     */
    public static byte[] bytes(String path) {
        try (InputStream in = Fixtures.class.getResourceAsStream("/fixtures/" + path)) {
            if (in == null) {
                throw new IllegalArgumentException("There is no fixture " + path);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
