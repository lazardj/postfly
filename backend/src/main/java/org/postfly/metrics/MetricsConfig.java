package org.postfly.metrics;

import org.postfly.common.RawSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;

@Configuration(proxyBeanMethods = false)
class MetricsConfig {

    private static final Logger log = LoggerFactory.getLogger(MetricsConfig.class);

    /**
     * Read at startup, so that a token that cannot be used stops the application. It is read as it
     * is ({@link RawSettings}): a token can have any punctuation in it.
     */
    @Bean
    MetricsToken metricsToken(ConfigurableEnvironment environment) {
        MetricsToken token =
                MetricsToken.parse(RawSettings.read(environment, MetricsToken.VARIABLE));
        log.info(
                "Metrics: /actuator/prometheus is {}",
                token.isSet()
                        ? "open to the token of " + MetricsToken.VARIABLE
                        : "closed, because " + MetricsToken.VARIABLE + " is not set");
        return token;
    }
}
