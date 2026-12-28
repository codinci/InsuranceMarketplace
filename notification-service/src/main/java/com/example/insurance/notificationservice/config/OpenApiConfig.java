package com.example.insurance.notificationservice.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The bearer scheme that secured operations reference by name. */
@Configuration
public class OpenApiConfig {

  @Bean
  OpenAPI notificationOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("notification-service")
                .version("v1")
                .description("The notifications a customer has received."))
        .components(
            new Components()
                .addSecuritySchemes(
                    "bearerAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")));
  }
}
