package com.tomato.live.docs;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@OpenAPIDefinition(info = @Info(title = "Tomato Live", version = "1.0.0",
        description = "Food delivery backend for customers, restaurants and riders. "
                + "Sign in to obtain a one-hour JWT. Only enabled operations are listed."))
@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer",
        bearerFormat = "JWT", description = "Paste the raw JWT without the Bearer prefix.")
public class OpenApiConfig {
    // Actuator owns this endpoint, so it cannot be annotated on an application controller.
    @Bean
    OpenApiCustomizer healthDocumentation() {
        return api -> api.path("/actuator/health", new PathItem().get(new Operation()
                .operationId("health").addTagsItem("Operations").summary("Check service health")
                .responses(new ApiResponses()
                        .addApiResponse("200", healthResponse("UP"))
                        .addApiResponse("503", healthResponse("DOWN")))));
    }

    private ApiResponse healthResponse(String status) {
        var schema = new ObjectSchema().addProperty("status", new StringSchema().example(status));
        return new ApiResponse().description("Aggregate service status")
                .content(new Content().addMediaType("application/json", new MediaType().schema(schema)));
    }
}
