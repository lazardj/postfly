package org.postfly.crypto;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

/**
 * Something that an instance keeps about itself in its database. There is one so far: the check of
 * the encryption key ({@link KeyCheck}).
 *
 * <p>SQL inserts a setting, and nothing changes one.
 */
@Entity
@Immutable
@Table(name = "instance_settings")
public class InstanceSetting {

    @Id private String name;

    private String value;

    protected InstanceSetting() {}

    public InstanceSetting(String name, String value) {
        this.name = name;
        this.value = value;
    }

    public String getName() {
        return name;
    }

    public String getValue() {
        return value;
    }
}
