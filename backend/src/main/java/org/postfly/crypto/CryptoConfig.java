package org.postfly.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class CryptoConfig {

    /**
     * Built at startup, so a missing or invalid key stops the application before it serves
     * anything.
     */
    @Bean
    SecretCipher secretCipher(@Value("${postfly.encryption-key:}") String encryptionKey) {
        return new SecretCipher(EncryptionKey.parse(encryptionKey));
    }
}
