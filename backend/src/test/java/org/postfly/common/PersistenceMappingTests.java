package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.type.Type;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;

/** Rules that every entity follows, checked on the mapping that Hibernate has built. */
@IntegrationTest
class PersistenceMappingTests {

    @Autowired private EntityManagerFactory entityManagerFactory;

    /**
     * For a value that could be edited in place, Hibernate keeps a second copy to compare with, and
     * makes that copy for every row it reads. For a JSON value that means writing it out and
     * parsing it again. Receiving a webhook reads a source and its connections, so this would be
     * paid for every webhook.
     *
     * <p>No value in an entity is edited in place: it is replaced. The converters say so with
     * {@code @Immutable}. A new kind of value that does not say so shows up here.
     *
     * <p>An entity that never changes as a whole, like an event, is not compared at all, so nothing
     * of it is copied either. That matters for the body of an event, which can be large.
     */
    @Test
    void noValueIsCopiedWhenARowIsRead() {
        List<String> all = new ArrayList<>();
        List<String> copied = new ArrayList<>();
        List<String> neverChanging = new ArrayList<>();
        entityManagerFactory
                .unwrap(SessionFactoryImplementor.class)
                .getMappingMetamodel()
                .forEachEntityDescriptor(entity -> {
                    String name = entity.getMappedClass().getSimpleName();
                    if (!entity.isMutable()) {
                        neverChanging.add(name);
                        return;
                    }
                    String[] names = entity.getPropertyNames();
                    Type[] types = entity.getPropertyTypes();
                    for (int i = 0; i < names.length; i++) {
                        String attribute = name + "." + names[i];
                        all.add(attribute);
                        if (types[i].isMutable()) {
                            copied.add(attribute);
                        }
                    }
                });

        assertThat(all)
                .as("the attributes with a converter are among those that were looked at")
                .contains(
                        "Source.verifierConfig",
                        "Source.secret",
                        "Source.dedupeMode",
                        "Destination.headers",
                        "Destination.signingSecret",
                        "Connection.filterRules",
                        "Connection.retryPolicy");
        assertThat(copied).isEmpty();
        assertThat(neverChanging)
                .containsExactlyInAnyOrder(
                        "Event",
                        "Delivery",
                        "DeliveryAttempt",
                        "Session",
                        "SignInAttempt",
                        "ApiKey",
                        "InstanceSetting");
    }
}
