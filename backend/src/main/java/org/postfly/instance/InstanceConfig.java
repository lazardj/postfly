package org.postfly.instance;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class InstanceConfig {

    /**
     * Read at startup, so that an address that cannot be used stops the application before it shows
     * the address to anyone. The setting has no default here: the one of Postfly is in
     * application.yml.
     */
    @Bean
    PublicUrl publicUrl(@Value("${postfly.public-url}") String setting) {
        return PublicUrl.parse(setting);
    }
}
