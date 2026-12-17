package org.postfly.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Starts, finds and ends sessions.
 *
 * <p>A session ends by itself in two ways: {@link #LIFETIME} after it started, whatever happens,
 * and when nobody has used it for {@link #MAY_GO_UNUSED}.
 */
@Service
public class Sessions {

    /** How long a session lasts at most. */
    public static final Duration LIFETIME = Duration.ofDays(30);

    /** How long a session may go unused before it ends. */
    public static final Duration MAY_GO_UNUSED = Duration.ofDays(7);

    /**
     * How far the noted time of the last use may fall behind. Noting every use would write to the
     * database for every request of the web app.
     */
    static final Duration NOTED_EVERY = Duration.ofMinutes(1);

    private final SessionRepository sessions;
    private final Clock clock;

    Sessions(SessionRepository sessions, Clock clock) {
        this.sessions = sessions;
        this.clock = clock;
    }

    /**
     * Starts a session for the user. Sessions of anyone that have ended are deleted on the way, so
     * that they do not pile up.
     *
     * @return the token of the session, for the cookie. It is not stored and cannot be had again.
     */
    @Transactional
    public String start(User user) {
        Instant now = clock.instant();
        sessions.deleteEnded(now, now.minus(MAY_GO_UNUSED));
        String token = SessionToken.create();
        sessions.save(new Session(user, SessionToken.hash(token), now, now.plus(LIFETIME)));
        return token;
    }

    /**
     * Who the token signs in, if it is the token of a session that has not ended.
     *
     * @param token what a request sent as its session cookie. It may be anything.
     */
    public Optional<SignedIn> find(String token) {
        if (!SessionToken.hasTheForm(token)) {
            return Optional.empty();
        }
        Session session = sessions.findByTokenHash(SessionToken.hash(token)).orElse(null);
        if (session == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (!session.isValidAt(now, MAY_GO_UNUSED)) {
            sessions.deleteByTokenHash(session.getTokenHash());
            return Optional.empty();
        }
        if (!now.isBefore(session.getLastSeenAt().plus(NOTED_EVERY))) {
            sessions.noteUse(session.getId(), now);
        }
        User user = session.getUser();
        return Optional.of(new SignedIn(user.getId(), user.getEmail(), session.getId()));
    }

    /**
     * Ends the session with this token, if there is one.
     *
     * @param token what a request sent as its session cookie. It may be anything.
     */
    public void end(String token) {
        if (SessionToken.hasTheForm(token)) {
            sessions.deleteByTokenHash(SessionToken.hash(token));
        }
    }
}
