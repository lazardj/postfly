package org.postfly.auth;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface ApiKeyRepository extends JpaRepository<ApiKey, UUID> {

    /**
     * @param keyHash the key as {@link ApiKeySecret#hash} returns it
     */
    Optional<ApiKey> findByKeyHash(String keyHash);

    /** Every key, also the revoked ones, the newest first. */
    List<ApiKey> findAllByOrderByCreatedAtDescIdDesc();

    /**
     * Notes that the key was used. A statement that sets this one column, and not a change of the
     * entity: writing the whole row back would undo a revocation that happened in the meantime.
     */
    @Transactional
    @Modifying
    @Query(value = "UPDATE api_keys SET last_used_at = :now WHERE id = :id", nativeQuery = true)
    void noteUse(@Param("id") UUID id, @Param("now") Instant now);

    /**
     * Revokes the key. A key that is revoked already keeps the time of its first revocation.
     *
     * @return how many keys were revoked by this call: one, or none if there is no such key or it
     *     was revoked before
     */
    @Transactional
    @Modifying
    @Query(
            value = "UPDATE api_keys SET revoked_at = :now WHERE id = :id AND revoked_at IS NULL",
            nativeQuery = true)
    int revoke(@Param("id") UUID id, @Param("now") Instant now);
}
