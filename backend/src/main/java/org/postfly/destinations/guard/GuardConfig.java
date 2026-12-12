package org.postfly.destinations.guard;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class GuardConfig {

    private static final Logger log = LoggerFactory.getLogger(GuardConfig.class);

    /**
     * Built at startup, so an allowlist that cannot be used stops the application before it sends
     * anything.
     */
    @Bean
    DestinationGuard destinationGuard(
            @Value("${postfly.destinations.allow-private:true}") boolean allowPrivate,
            @Value("${postfly.destinations.allowlist:}") String allowlist) {
        Allowlist list = Allowlist.parse(allowlist);
        log.info(
                "Destinations: private network addresses are {}, {}",
                allowPrivate ? "allowed" : "blocked",
                list.isEmpty() ? "no allowlist is set" : "limited to the allowlist");
        return new DestinationGuard(allowPrivate, list, HostResolver.system());
    }
}
