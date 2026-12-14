package org.postfly.auth;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * An email that is already taken shows when the change is written to the database: {@code
 * saveAndFlush} throws a {@link org.springframework.dao.DataIntegrityViolationException} then.
 */
public interface UserRepository extends JpaRepository<User, UUID> {

    /**
     * @param email the address in the form that {@link EmailAddress#normalize} returns
     */
    Optional<User> findByEmail(String email);

    /**
     * Keeps every other transaction from creating, changing or deleting a user until this one ends.
     * Another transaction that calls this waits for that long as well.
     *
     * <p>This is how "create the admin, if there is no user yet" holds when two try it at the same
     * moment: the second one counts the users only after the first one is done. Call it before the
     * transaction changes a user itself. Two transactions that each changed one first would wait
     * for each other.
     */
    @Modifying
    @Query(value = "LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE", nativeQuery = true)
    void lockAgainstChanges();
}
