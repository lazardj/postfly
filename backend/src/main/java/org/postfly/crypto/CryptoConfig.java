package org.postfly.crypto;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class CryptoConfig {

    /**
     * Built at startup, after the migrations, so that an instance without a key that fits its
     * database stops before it serves anything, and before anything is encrypted or decrypted.
     */
    @Bean
    SecretCipher secretCipher(EncryptionKeys keys) {
        return new SecretCipher(keys.resolve());
    }
}
