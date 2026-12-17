package org.postfly.openapi;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The OpenAPI document of the admin API, at {@code /api/openapi.json}. springdoc writes it from the
 * controllers when it is asked for. The web app's client is generated from it, so it has to say
 * what the API takes and what it answers, exactly.
 *
 * <p>What springdoc cannot see in a controller is said next to the controller: which fields of an
 * answer can be {@code null} ({@code @Nullable}), what a request can name ({@link ApiSchemas}) and
 * which query parameters a list takes ({@code @Parameter}). What holds for every part of the API is
 * said once, in {@link DocumentRules}.
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    static final String TITLE = "Postfly API";

    @Bean
    OpenAPI document(@Value("${postfly.version}") String version) {
        return new OpenAPI()
                .info(
                        new Info()
                                .title(TITLE)
                                .version(version)
                                .license(
                                        new License()
                                                .name("Apache License, Version 2.0")
                                                .identifier("Apache-2.0")))
                // The API is at the address that the document comes from. Without this, springdoc
                // writes the address of the request that asked for the document first.
                .servers(List.of(new Server().url("/")));
    }

    @Bean
    OpenApiCustomizer documentRules(List<ApiSchemas> declared) {
        return new DocumentRules(declared);
    }
}
