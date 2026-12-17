package org.postfly.auth;

import java.text.Normalizer;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Hashes passwords, and checks a password against its hash.
 *
 * <p>The hash is Argon2id, with the cost that OWASP recommends as the least: 19 MiB of memory and
 * two passes. A stored hash begins with <code>{argon2}</code> and says with which cost it was made,
 * so the cost or the algorithm can change later without making the old hashes unreadable.
 *
 * <p>Two things happen around the hashing:
 *
 * <ul>
 *   <li>The password is first brought into the one form that Unicode defines for it (NFKC). The
 *       letter "č" can reach Postfly as one character or as a "c" followed by a combining caron,
 *       depending on the device it is typed on. Both are the same password.
 *   <li>Only a few passwords are hashed at the same time. Every hash needs its 19 MiB while it is
 *       computed. Without a limit, a flood of sign-in requests would use up the memory.
 * </ul>
 */
@Component
final class PasswordHasher implements PasswordEncoder {

    /** The name in front of a hash that this class makes. */
    static final String ARGON2 = "argon2";

    static final int MEMORY_KIB = 19456;
    static final int PASSES = 2;

    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final int THREADS_PER_HASH = 1;

    private final PasswordEncoder hashing;
    private final Semaphore room;

    /** As many hashes at once as there are processors: computing one keeps a processor busy. */
    PasswordHasher() {
        this(argon2id(MEMORY_KIB, PASSES), Runtime.getRuntime().availableProcessors());
    }

    /**
     * @param hashing what does the hashing
     * @param atOnce how many passwords it works on at the same time, at most
     */
    PasswordHasher(PasswordEncoder hashing, int atOnce) {
        this.hashing = hashing;
        this.room = new Semaphore(atOnce);
    }

    /** Argon2id hashing with the cost given, marked with the name in front of each hash. */
    static PasswordEncoder argon2id(int memoryKib, int passes) {
        Argon2PasswordEncoder argon2 =
                new Argon2PasswordEncoder(
                        SALT_BYTES, HASH_BYTES, THREADS_PER_HASH, memoryKib, passes);
        DelegatingPasswordEncoder marked =
                new DelegatingPasswordEncoder(ARGON2, Map.of(ARGON2, argon2));
        // No password matches a hash that was not made here. The default is an exception, and
        // signing in would then answer differently for such a user than for a wrong password.
        marked.setDefaultPasswordEncoderForMatches(new NothingMatches());
        return marked;
    }

    private static final class NothingMatches implements PasswordEncoder {

        @Override
        public String encode(CharSequence password) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean matches(CharSequence password, String hash) {
            return false;
        }
    }

    @Override
    public String encode(CharSequence password) {
        String normalized = normalize(password);
        room.acquireUninterruptibly();
        try {
            return hashing.encode(normalized);
        } finally {
            room.release();
        }
    }

    @Override
    public boolean matches(CharSequence password, String hash) {
        String normalized = normalize(password);
        room.acquireUninterruptibly();
        try {
            return hashing.matches(normalized, hash);
        } finally {
            room.release();
        }
    }

    /** Whether the hash was made with a lower cost than hashes are made with now. */
    @Override
    public boolean upgradeEncoding(String hash) {
        return hashing.upgradeEncoding(hash);
    }

    private static String normalize(CharSequence password) {
        return password == null ? null : Normalizer.normalize(password, Normalizer.Form.NFKC);
    }
}
