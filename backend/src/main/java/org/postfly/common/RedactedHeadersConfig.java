package org.postfly.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class RedactedHeadersConfig {

    private static final Logger log = LoggerFactory.getLogger(RedactedHeadersConfig.class);

    /**
     * Read at startup, so that a list that cannot be used stops the application before it answers
     * anyone. The setting has no default here: the headers that Postfly hides by itself are in
     * application.yml, and a start without that file must not show every value.
     */
    @Bean
    RedactedHeaders redactedHeaders(@Value("${postfly.redacted-headers}") String setting) {
        RedactedHeaders redacted = RedactedHeaders.parse(setting);
        if (redacted.isEmpty()) {
            log.warn(
                    "The API shows the value of every header of an event, because {} is set to"
                            + " nothing",
                    RedactedHeaders.VARIABLE);
        } else {
            log.info(
                    "The API shows these headers of an event without their values: {}",
                    String.join(", ", redacted.names()));
        }
        return redacted;
    }
}
