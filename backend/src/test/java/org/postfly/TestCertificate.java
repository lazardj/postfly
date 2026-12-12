package org.postfly;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * A certificate that a test makes for itself, so that it can run a server that speaks TLS. Nobody
 * has signed it, so a client accepts it only if it is told to trust this very certificate.
 */
public final class TestCertificate {

    /** The password of the file, and of the key in it. */
    public static final String PASSWORD = "changeit";

    private TestCertificate() {}

    /**
     * Makes a key and a certificate for the host name, with the JDK's keytool.
     *
     * @return a PKCS12 file in the directory. A server can use it as its key store, and a client
     *     can use the same file as its trust store.
     */
    public static Path create(Path directory, String hostName) {
        Path store = directory.resolve(hostName + ".p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        try {
            Process process =
                    new ProcessBuilder(
                                    keytool.toString(),
                                    "-genkeypair",
                                    "-alias",
                                    "stub",
                                    "-keyalg",
                                    "EC",
                                    "-dname",
                                    "CN=" + hostName,
                                    "-ext",
                                    "SAN=dns:" + hostName,
                                    "-validity",
                                    "2",
                                    "-storetype",
                                    "PKCS12",
                                    "-keystore",
                                    store.toString(),
                                    "-storepass",
                                    PASSWORD)
                            .redirectErrorStream(true)
                            .start();
            String output = new String(process.getInputStream().readAllBytes());
            if (!process.waitFor(1, TimeUnit.MINUTES) || process.exitValue() != 0) {
                throw new IllegalStateException("keytool made no certificate: " + output);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return store;
    }

    /** What a server needs to show the certificate in the file. */
    public static SSLContext serverContext(Path store) {
        try (InputStream in = Files.newInputStream(store)) {
            KeyStore keys = KeyStore.getInstance("PKCS12");
            keys.load(in, PASSWORD.toCharArray());
            KeyManagerFactory factory =
                    KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            factory.init(keys, PASSWORD.toCharArray());
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(factory.getKeyManagers(), null, null);
            return context;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
