package org.postfly.crypto;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.Optional;
import javax.crypto.SecretKey;

/**
 * The file in the data folder that keeps the encryption key of an instance whose key is not set in
 * the environment: {@code encryption.key}, the Base64 form of the key on one line.
 *
 * <p>The file is written once and never replaced. Whoever finds one uses its key.
 */
final class KeyFile {

    static final String NAME = "encryption.key";

    private final Path file;
    private final boolean hardLinks;

    KeyFile(Path dataDir) {
        this(dataDir, true);
    }

    /**
     * @param hardLinks {@code false} writes the file as on a file system that has no hard links
     */
    KeyFile(Path dataDir, boolean hardLinks) {
        this.file = dataDir.toAbsolutePath().normalize().resolve(NAME);
        this.hardLinks = hardLinks;
    }

    Path path() {
        return file;
    }

    /**
     * The key that the file has, or nothing if there is no file.
     *
     * @throws InvalidEncryptionKeyException if there is a file and it has no key that can be used
     */
    Optional<SecretKey> read() {
        String action =
                """
                Restore %s from your backup, or set %s to the key that this instance was set up \
                with. Postfly does not replace the file: a new key cannot read the secrets that \
                were stored with the old one.\
                """
                        .formatted(file, EncryptionKey.VARIABLE);
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            // Only the kind of failure is named: no text of an exception gets into the message.
            throw new InvalidEncryptionKeyException(
                    "The key file %s cannot be read (%s)."
                            .formatted(file, e.getClass().getSimpleName()),
                    action);
        }
        return Optional.of(EncryptionKey.parse(text, "The key file " + file, action));
    }

    /**
     * Makes a key and writes it to the file, which only the user that Postfly runs as can read
     * ({@code 0600}).
     *
     * <p>The file shows up whole or not at all, and it does not replace one that is there. If
     * another instance with the same data folder wrote its key in the same moment, this one takes
     * that key, so that both have the one that the file keeps.
     *
     * @throws InvalidEncryptionKeyException if the file cannot be written
     */
    Written create(SecureRandom random) {
        SecretKey key = EncryptionKey.generate(random);
        Path folder = file.getParent();
        Path draft = null;
        try {
            Files.createDirectories(folder);
            draft = Files.createTempFile(folder, NAME + ".", ".tmp", ownerOnly(folder));
            write(draft, EncryptionKey.base64(key) + "\n");
            try {
                place(draft);
            } catch (FileAlreadyExistsException e) {
                return new Written(theirs(), false);
            }
            flush(folder);
            return new Written(key, true);
        } catch (IOException | UnsupportedOperationException e) {
            throw new InvalidEncryptionKeyException(
                    "Postfly cannot keep an encryption key: it cannot write %s (%s)."
                            .formatted(file, e.getClass().getSimpleName()),
                    """
                    Give Postfly a folder that it can write and that is still there after a \
                    restart, such as a volume mounted at %s (POSTFLY_DATA_DIR names the folder). \
                    Or set %s.\
                    """
                            .formatted(folder, EncryptionKey.VARIABLE));
        } finally {
            if (draft != null) {
                try {
                    Files.deleteIfExists(draft);
                } catch (IOException e) {
                    // A draft that stays does no harm: it is no key file, and nothing reads it.
                }
            }
        }
    }

    /**
     * Takes the file away again. For a key that this start made and that nothing was stored with,
     * when the database turns out to have the key of another instance.
     */
    void delete() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            // The start is refused either way, and the next one says that the key does not fit.
        }
    }

    /** A key with whether this start wrote it, or found it written by another instance. */
    record Written(SecretKey key, boolean byThisStart) {}

    private SecretKey theirs() {
        return read().orElseThrow(() ->
                new IllegalStateException(
                        "The key file " + file + " was there and is gone again."));
    }

    private static FileAttribute<?>[] ownerOnly(Path folder) {
        if (!folder.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return new FileAttribute<?>[0];
        }
        return new FileAttribute<?>[] {
            PosixFilePermissions.asFileAttribute(
                    EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))
        };
    }

    private static void write(Path draft, String text) throws IOException {
        try (FileChannel channel = FileChannel.open(draft, StandardOpenOption.WRITE)) {
            ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            channel.force(true);
        }
    }

    /**
     * Gives the draft its name. A hard link does that in one step that fails if the name is taken,
     * so that two instances cannot both believe that the file has their key.
     *
     * @throws FileAlreadyExistsException if there is a key file by now
     */
    private void place(Path draft) throws IOException {
        if (hardLinks) {
            try {
                Files.createLink(file, draft);
                return;
            } catch (FileAlreadyExistsException e) {
                throw e;
            } catch (IOException | UnsupportedOperationException e) {
                // A file system without hard links, such as a network share. Go on without.
            }
        }
        Files.move(draft, file);
    }

    /** Makes the name of the file outlast a power failure, where the file system can. */
    private static void flush(Path folder) {
        try (FileChannel channel = FileChannel.open(folder, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException e) {
            // Not every file system opens a folder. The file itself is flushed.
        }
    }
}
