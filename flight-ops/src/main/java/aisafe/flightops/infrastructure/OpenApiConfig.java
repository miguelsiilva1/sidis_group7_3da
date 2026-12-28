package aisafe.flightops.infrastructure;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The OpenAPI 3 description of the external API of Flight Operations (served at
 * {@code /v3/api-docs}; a copy is kept in docs/openapi/flight-ops.json). Every route needs a JWT
 * access token issued by Keycloak.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI flightOpsOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("AISafe Flight Operations API")
                        .version("v2")
                        .description("Scheduled flight operations and utilization reports of AISafe."))
                .components(new Components().addSecuritySchemes("bearer-jwt", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("Access token from Keycloak (realm aisafe, audience aisafe)")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
