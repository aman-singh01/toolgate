package io.github.amansingh01.toolgate.secrets;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Picks the key provider that wraps secrets' data keys: toolgate's master key, or Vault. */
@Configuration
class KeyProviderConfig {

    private static final Logger log = LoggerFactory.getLogger(KeyProviderConfig.class);

    @Bean
    KeyProvider keyProvider(ToolgateProperties properties, ObjectMapper mapper) {
        KeyProvider provider = switch (properties.secrets().provider()) {
            case LOCAL -> new LocalKeyProvider(properties);
            case VAULT -> new VaultKeyProvider(properties, mapper);
        };
        log.info("secrets: data keys are wrapped by {} ({})", provider.name(), provider.currentKeyRef());
        return provider;
    }
}
