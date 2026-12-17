package org.postfly.crypto;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface InstanceSettingRepository extends JpaRepository<InstanceSetting, String> {

    /**
     * Stores a setting unless there is one with this name, and leaves the one that there is as it
     * is. Instances that start at the same moment then all read the value of the one that was
     * first.
     *
     * <p>SQL, because it must not fail on a row that another instance has just inserted.
     *
     * @return 1 if the setting was stored, 0 if there was one
     */
    @Transactional
    @Modifying
    @Query(
            value =
                    """
                    INSERT INTO instance_settings (name, value)
                    VALUES (:name, :value)
                    ON CONFLICT (name) DO NOTHING
                    """,
            nativeQuery = true)
    int insertIfAbsent(@Param("name") String name, @Param("value") String value);
}
