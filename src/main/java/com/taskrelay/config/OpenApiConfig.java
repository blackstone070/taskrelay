package com.taskrelay.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Adds the X-API-Key header to Swagger UI's "Authorize" button. */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI taskRelayOpenApi() {
        return new OpenAPI()
                .info(new Info().title("TaskRelay API").version("1.0")
                        .description("Distributed job scheduler. Send your key in the X-API-Key header."))
                .components(new Components().addSecuritySchemes("apiKey",
                        new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("X-API-Key")))
                .addSecurityItem(new SecurityRequirement().addList("apiKey"));
    }
}
