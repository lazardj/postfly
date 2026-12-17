package org.postfly.crypto;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Optional;
import javax.crypto.SecretKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Finds the encryption key of this instance when it starts, and holds it against the database.
 *
 * <p>The key is the one of {@code POSTFLY_ENCRYPTION_KEY}. Without that, it is the one of the key
 * file in the data folder. Without that, and only for a database that was never set up with a key,
 * a new one is made and written to that file.
 *
 * <p>A database remembers the key that it was set up with by its check ({@link KeyCheck}). A key
 * that does not fit it is refused, and no key is made for a database that has a check: a new key
 * could read none of the secrets that are stored there, so the start fails and says how to bring
 * the old key back.
 *
 * <p>Nothing here logs a key or puts one into a message.
 */
@Component
class EncryptionKeys {

    private static final Logger log = LoggerFactory.getLogger(EncryptionKeys.class);

    private static final String DEFAULT_DATA_DIR = "./data";

    private final String configured;
    private final KeyFile file;
    private final InstanceSettingRepository settings;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    EncryptionKeys(
            @Value("${postfly.encryption-key:}") String configured,
            @Value("${postfly.data-dir:}") String dataDir,
            InstanceSettingRepository settings) {
        this(
                configured,
                new KeyFile(Path.of(dataDir.isBlank() ? DEFAULT_DATA_DIR : dataDir.strip())),
                settings);
    }

    EncryptionKeys(String configured, KeyFile file, InstanceSettingRepository settings) {
        this.configured = configured == null ? "" : configured;
        this.file = file;
        this.settings = settings;
    }

    /**
     * @throws InvalidEncryptionKeyException if this instance has no key that fits its database
     */
    SecretKey resolve() {
        Found found = find();
        // Whoever is first sets the check. Reading it back makes instances that start at the same
        // moment agree on one key: all but the first find a check that is not theirs.
        settings.insertIfAbsent(KeyCheck.NAME, KeyCheck.of(found.key()));
        String stored = settings.findById(KeyCheck.NAME).orElseThrow().getValue();
        if (!KeyCheck.matches(stored, found.key())) {
            if (found.from() == From.THIS_START) {
                file.delete();
            }
            throw doesNotFit(found.from());
        }
        if (found.from() == From.THIS_START) {
            log.warn(
                    "Postfly made a new encryption key and keeps it in {}. Back this file up:"
                            + " without it, the secrets that Postfly stores cannot be read.",
                    file.path());
        }
        return found.key();
    }

    private Found find() {
        if (!configured.isBlank()) {
            return new Found(
                    EncryptionKey.parse(
                            configured,
                            EncryptionKey.VARIABLE,
                            """
                            Set %s to the key that this instance was set up with: the Base64 form \
                            of 32 bytes.

                            A new instance needs no key from you. Without %s, Postfly makes one \
                            on its first start and keeps it in %s. To make one yourself:

                                openssl rand -base64 32\
                            """
                                    .formatted(
                                            EncryptionKey.VARIABLE,
                                            EncryptionKey.VARIABLE,
                                            file.path())),
                    From.VARIABLE);
        }
        Optional<SecretKey> kept = file.read();
        if (kept.isPresent()) {
            return new Found(kept.get(), From.FILE);
        }
        if (settings.existsById(KeyCheck.NAME)) {
            // An instance with the same data folder that starts at the same moment can have set
            // the database up since the look above. It writes its file before its check, so the
            // file is there by now if that is what happened.
            kept = file.read();
            if (kept.isPresent()) {
                return new Found(kept.get(), From.FILE);
            }
            throw new InvalidEncryptionKeyException(
                    "This database was set up with an encryption key, and Postfly has none:"
                            + " %s is not set, and there is no %s."
                                    .formatted(EncryptionKey.VARIABLE, file.path()),
                    """
                    Restore %s from your backup, or set %s to the original key. If the file is on \
                    a volume, check that the volume is mounted at %s.

                    Postfly makes no new key for this database: a new key cannot read the secrets \
                    that are stored in it.\
                    """
                            .formatted(
                                    file.path(), EncryptionKey.VARIABLE, file.path().getParent()));
        }
        KeyFile.Written written = file.create(random);
        return new Found(written.key(), written.byThisStart() ? From.THIS_START : From.FILE);
    }

    private InvalidEncryptionKeyException doesNotFit(From from) {
        String doesNotFit =
                "The encryption key does not match the one that this database was set up with.";
        return switch (from) {
            case VARIABLE ->
                    new InvalidEncryptionKeyException(
                            "%s It comes from %s.".formatted(doesNotFit, EncryptionKey.VARIABLE),
                            """
                            Set %s to the original key. Or take the variable away and restore %s \
                            from your backup, if the database was set up without the variable.\
                            """
                                    .formatted(EncryptionKey.VARIABLE, file.path()));
            case FILE ->
                    new InvalidEncryptionKeyException(
                            "%s It comes from %s.".formatted(doesNotFit, file.path()),
                            "Restore %s from your backup, or set %s to the original key."
                                    .formatted(file.path(), EncryptionKey.VARIABLE));
            case THIS_START ->
                    new InvalidEncryptionKeyException(
                            doesNotFit
                                    + " Another instance set the database up at the same moment,"
                                    + " with a key of its own.",
                            """
                            Instances that share a database share one key. Give this instance the \
                            key of the other one: set %s to the same key at both, or let both use \
                            one data folder (POSTFLY_DATA_DIR), so that both read one %s.

                            The key that this instance made is deleted. Nothing was stored with \
                            it.\
                            """
                                    .formatted(EncryptionKey.VARIABLE, KeyFile.NAME));
        };
    }

    /** Where a key comes from. */
    private enum From {
        VARIABLE,
        FILE,
        /** Made and written to the key file by this start. */
        THIS_START
    }

    private record Found(SecretKey key, From from) {}
}
