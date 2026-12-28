package aisafe.aircraftmaintenance.infrastructure;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The OpenAPI 3 description of the external API of Aircraft &amp; Maintenance (served at
 * {@code /v3/api-docs}; a copy is kept in docs/openapi/aircraft-maintenance.json). Every route needs
 * a JWT access token issued by Keycloak.
 */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI aircraftMaintenanceOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("AISafe Aircraft & Maintenance API")
                        .version("v3")
                        .description("Aircraft, their models and maintenance in AISafe; the aircraft are event sourced "
                                + "(their past state and event history under /api/v3/aircraft)."))
                .components(new Components().addSecuritySchemes("bearer-jwt", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("Access token from Keycloak (realm aisafe, audience aisafe)")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
