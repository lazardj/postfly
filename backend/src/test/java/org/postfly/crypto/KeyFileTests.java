package org.postfly.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.crypto.KeyFile.Written;

class KeyFileTests {

    private static final String KEY = "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=";

    private final SecureRandom random = new SecureRandom();

    @TempDir private Path temp;

    private Path folder;
    private Path file;

    @BeforeEach
    void setUp() {
        assumeTrue(
                temp.getFileSystem().supportedFileAttributeViews().contains("posix"),
                "the permissions of a file are checked as POSIX has them");
        folder = temp.resolve("data");
        file = folder.resolve("encryption.key");
    }

    @AfterEach
    void letTheFolderBeDeleted() throws IOException {
        if (Files.isDirectory(folder)) {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        }
    }

    // Where the file is

    @Test
    void fileIsEncryptionKeyInTheDataFolder() {
        assertThat(new KeyFile(folder).path()).isEqualTo(file);
        assertThat(KeyFile.NAME).isEqualTo("encryption.key");
    }

    @Test
    void pathOfTheFileIsWholeAlsoForAFolderThatIsNamedFromHere() {
        Path path = new KeyFile(Path.of("./data")).path();

        assertThat(path).isAbsolute();
        assertThat(path).isEqualTo(Path.of("").toAbsolutePath().resolve("data/encryption.key"));
        assertThat(path.toString()).doesNotContain("/./");
    }

    // Reading

    @Test
    void thereIsNoKeyWithoutAFolder() {
        assertThat(new KeyFile(folder).read()).isEmpty();
        assertThat(folder).as("reading creates nothing").doesNotExist();
    }

    @Test
    void thereIsNoKeyWithoutAFile() throws IOException {
        Files.createDirectories(folder);

        assertThat(new KeyFile(folder).read()).isEmpty();
        assertThat(folder).isEmptyDirectory();
    }

    @ParameterizedTest
    @ValueSource(strings = {KEY, KEY + "\n", "  " + KEY + " \r\n"})
    void readsTheKeyOfTheFile(String content) throws IOException {
        write(content);

        SecretKey key = new KeyFile(folder).read().orElseThrow();

        assertThat(EncryptionKey.base64(key)).isEqualTo(KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not base64!", "this-is-the-passphrase-of-the-admin"})
    void fileThatIsNotBase64IsRefused(String content) throws IOException {
        write(content);

        assertThatThrownBy(() -> new KeyFile(folder).read())
                .isInstanceOfSatisfying(
                        InvalidEncryptionKeyException.class,
                        refusal -> {
                            assertThat(refusal)
                                    .hasMessage("The key file " + file + " is not valid Base64.")
                                    .hasNoCause();
                            assertThat(refusal.getAction())
                                    .contains("Restore " + file + " from your backup")
                                    .contains("set POSTFLY_ENCRYPTION_KEY to the key")
                                    .contains("Postfly does not replace the file")
                                    .doesNotContain(content);
                        });
        assertThat(file).as("the file stays as it is").hasContent(content);
    }

    @Test
    void fileWithAKeyOfTheWrongLengthIsRefused() throws IOException {
        write("AQIDBAUGBwgJCgsMDQ4PEA==");

        assertThatThrownBy(() -> new KeyFile(folder).read())
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage(
                        "The key file "
                                + file
                                + " must be the Base64 form of exactly 32 bytes, but it decodes"
                                + " to 16.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n", "   "})
    void emptyFileIsRefused(String content) throws IOException {
        write(content);

        assertThatThrownBy(() -> new KeyFile(folder).read())
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage("The key file " + file + " is empty.");
        assertThat(file).hasContent(content);
    }

    @Test
    void fileThatCannotBeReadIsRefusedAndNotTakenForMissing() throws IOException {
        assumeFalse(isRoot(), "root reads every file");
        write(KEY);
        Files.setPosixFilePermissions(file, Set.of());

        assertThatThrownBy(() -> new KeyFile(folder).read())
                .isInstanceOfSatisfying(
                        InvalidEncryptionKeyException.class,
                        refusal -> {
                            assertThat(refusal)
                                    .hasMessage(
                                            "The key file "
                                                    + file
                                                    + " cannot be read (AccessDeniedException).")
                                    .hasNoCause();
                            assertThat(refusal.getAction()).contains("Restore " + file);
                        });
    }

    @Test
    void folderInThePlaceOfTheFileIsRefused() throws IOException {
        Files.createDirectories(file);

        assertThatThrownBy(() -> new KeyFile(folder).read())
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessageStartingWith("The key file " + file + " cannot be read (");
    }

    @Test
    void fileInThePlaceOfTheDataFolderIsRefused() throws IOException {
        Files.writeString(folder, "this is no folder");

        assertThatThrownBy(() -> new KeyFile(folder).read())
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessageStartingWith("The key file " + file + " cannot be read (");
        assertThat(folder).hasContent("this is no folder");
    }

    // Writing

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void writesANewKeyThatOnlyItsOwnerCanRead(boolean hardLinks) throws IOException {
        KeyFile keyFile = new KeyFile(folder, hardLinks);

        Written written = keyFile.create(random);

        assertThat(written.byThisStart()).isTrue();
        assertThat(Files.getPosixFilePermissions(file))
                .containsExactlyInAnyOrder(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        String content = Files.readString(file);
        assertThat(content)
                .as("the Base64 form of the key on one line")
                .isEqualTo(EncryptionKey.base64(written.key()) + "\n")
                .matches("[A-Za-z0-9+/]{43}=\n");
        assertThat(keyFile.read()).contains(written.key());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void nothingButTheKeyFileIsLeftInTheFolder(boolean hardLinks) throws IOException {
        new KeyFile(folder, hardLinks).create(random);

        assertThat(namesIn(folder)).containsExactly("encryption.key");
    }

    @Test
    void createsTheDataFolderWithTheFoldersAboveIt() {
        Path deep = temp.resolve("a/b/data");

        new KeyFile(deep).create(random);

        assertThat(deep.resolve("encryption.key")).isRegularFile();
    }

    @Test
    void everyKeyIsANewOne() {
        Written one = new KeyFile(temp.resolve("one")).create(random);
        Written other = new KeyFile(temp.resolve("other")).create(random);

        assertThat(other.key()).isNotEqualTo(one.key());
    }

    /**
     * The file can show up between the look for it and the writing: another instance with the same
     * data folder was first. Its key is the one that the folder keeps, so it is the one to use.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void fileThatIsThereIsNotReplacedAndItsKeyIsTaken(boolean hardLinks) throws IOException {
        write(KEY + "\n");

        Written written = new KeyFile(folder, hardLinks).create(random);

        assertThat(written.byThisStart()).isFalse();
        assertThat(EncryptionKey.base64(written.key())).isEqualTo(KEY);
        assertThat(file).hasContent(KEY + "\n");
        assertThat(namesIn(folder)).containsExactly("encryption.key");
    }

    @Test
    void fileThatIsThereAndHasNoKeyIsNotReplacedEither() throws IOException {
        write("not a key");

        assertThatThrownBy(() -> new KeyFile(folder).create(random))
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessage("The key file " + file + " is not valid Base64.");
        assertThat(file).hasContent("not a key");
        assertThat(namesIn(folder)).containsExactly("encryption.key");
    }

    @Test
    void instancesThatWriteAtTheSameMomentAllHaveTheKeyThatTheFileKeeps() throws Exception {
        int instances = 12;
        CyclicBarrier together = new CyclicBarrier(instances);
        List<Callable<Written>> starts = new ArrayList<>();
        for (int i = 0; i < instances; i++) {
            starts.add(() -> {
                together.await();
                return new KeyFile(folder).create(new SecureRandom());
            });
        }

        List<Written> written = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(instances)) {
            for (Future<Written> start : threads.invokeAll(starts)) {
                written.add(start.get());
            }
        }

        SecretKey kept = new KeyFile(folder).read().orElseThrow();
        assertThat(written).extracting(Written::key).containsOnly(kept);
        assertThat(written).filteredOn(Written::byThisStart).hasSize(1);
        assertThat(namesIn(folder)).containsExactly("encryption.key");
    }

    @Test
    void folderThatCannotBeWrittenIsRefused() throws IOException {
        assumeFalse(isRoot(), "root writes everywhere");
        Files.createDirectories(folder);
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-x------"));

        assertThatThrownBy(() -> new KeyFile(folder).create(random))
                .isInstanceOfSatisfying(
                        InvalidEncryptionKeyException.class,
                        refusal -> {
                            assertThat(refusal)
                                    .hasMessage(
                                            "Postfly cannot keep an encryption key: it cannot write"
                                                    + " "
                                                    + file
                                                    + " (AccessDeniedException).")
                                    .hasNoCause();
                            assertThat(refusal.getAction())
                                    .contains("a volume mounted at " + folder)
                                    .contains("POSTFLY_DATA_DIR names the folder")
                                    .contains("Or set POSTFLY_ENCRYPTION_KEY.");
                        });
        assertThat(folder).isEmptyDirectory();
    }

    @Test
    void folderThatCannotBeCreatedIsRefused() throws IOException {
        Files.writeString(temp.resolve("taken"), "a file");
        Path below = temp.resolve("taken/data");

        assertThatThrownBy(() -> new KeyFile(below).create(random))
                .isInstanceOf(InvalidEncryptionKeyException.class)
                .hasMessageStartingWith(
                        "Postfly cannot keep an encryption key: it cannot write "
                                + below.resolve("encryption.key")
                                + " (");
    }

    // Taking it away

    @Test
    void deletesTheFile() {
        KeyFile keyFile = new KeyFile(folder);
        keyFile.create(random);

        keyFile.delete();

        assertThat(file).doesNotExist();
        assertThat(keyFile.read()).isEmpty();
    }

    @Test
    void deletingAFileThatIsNotThereIsFine() {
        new KeyFile(folder).delete();

        assertThat(folder).doesNotExist();
    }

    private void write(String content) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(file, content);
    }

    private static List<String> namesIn(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(path -> path.getFileName().toString()).toList();
        }
    }

    private static boolean isRoot() {
        return "root".equals(System.getProperty("user.name"));
    }
}
