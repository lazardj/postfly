package org.postfly.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class TrustedProxiesConfig {

    private static final Logger log = LoggerFactory.getLogger(TrustedProxiesConfig.class);

    /**
     * Read at startup, so that a list that cannot be used stops the application before it answers
     * anyone.
     */
    @Bean
    TrustedProxies trustedProxies(@Value("${postfly.trusted-proxies:}") String setting) {
        TrustedProxies proxies = TrustedProxies.parse(setting);
        log.info(
                "Reverse proxies: {} and {} are believed from {}",
                ForwardedRequestFilter.FORWARDED_FOR,
                ForwardedRequestFilter.FORWARDED_PROTO,
                proxies.isEmpty() ? "nobody, because none is set" : "the ones that are set");
        return proxies;
    }
}
