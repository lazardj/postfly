package org.postfly.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@IntegrationTest
@Transactional
class UserRepositoryTests {

    private static final String HASH = "{argon2}$argon2id$v=19$m=19456,t=2,p=1$c2FsdA$aGFzaA";

    @Autowired private UserRepository users;

    @Autowired private JdbcClient jdbc;

    @Autowired private EntityManager entityManager;

    @Test
    void savedUserIsReadBackWithEveryField() {
        User user = new User("ana@example.test", HASH);

        UUID id = users.saveAndFlush(user).getId();

        User found = reload(id);
        assertThat(found).as("read from the database, not from memory").isNotSameAs(user);
        assertThat(found.getId().version()).as("ids are UUIDv7").isEqualTo(7);
        assertThat(found.getEmail()).isEqualTo("ana@example.test");
        assertThat(found.getPasswordHash()).isEqualTo(HASH);
        assertThat(found.getRole()).isEqualTo("admin");
        assertThat(found.getCreatedAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(user.getCreatedAt())
                .as("the user carries the time that was stored")
                .isEqualTo(found.getCreatedAt());
    }

    @Test
    void newUserHasTheRoleThatTheTableGivesByDefault() {
        UUID byTable =
                jdbc.sql(
                                """
                                INSERT INTO users (email, password_hash)
                                VALUES ('by-table@example.test', 'hash')
                                RETURNING id
                                """)
                        .query(UUID.class)
                        .single();
        UUID byClass = users.saveAndFlush(new User("by-class@example.test", HASH)).getId();

        assertThat(reload(byClass).getRole()).isEqualTo(reload(byTable).getRole());
    }

    @Test
    void userIsFoundByEmail() {
        users.saveAndFlush(new User("ana@example.test", HASH));
        users.saveAndFlush(new User("ben@example.test", HASH));
        entityManager.clear();

        assertThat(users.findByEmail("ben@example.test"))
                .hasValueSatisfying(
                        user -> assertThat(user.getEmail()).isEqualTo("ben@example.test"));
        assertThat(users.findByEmail("eve@example.test")).isEmpty();
    }

    @Test
    void emailIsTakenOnlyOnce() {
        users.saveAndFlush(new User("ana@example.test", HASH));

        assertThatThrownBy(() -> users.saveAndFlush(new User("ana@example.test", "other")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void changedPasswordIsStoredAndNothingElseChanges() {
        User user = users.saveAndFlush(new User("ana@example.test", HASH));
        Instant createdAt = reload(user.getId()).getCreatedAt();

        User toChange = users.findById(user.getId()).orElseThrow();
        toChange.changePassword("{argon2}another");
        users.flush();

        User found = reload(user.getId());
        assertThat(found.getPasswordHash()).isEqualTo("{argon2}another");
        assertThat(found.getEmail()).isEqualTo("ana@example.test");
        assertThat(found.getRole()).isEqualTo("admin");
        assertThat(found.getCreatedAt()).isEqualTo(createdAt);
    }

    private User reload(UUID id) {
        entityManager.clear();
        return users.findById(id).orElseThrow();
    }
}
