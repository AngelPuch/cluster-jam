package com.clusterjam.catalog.interfaces.http.openapi;

import java.util.List;

import com.clusterjam.catalog.interfaces.http.common.errors.dto.ProblemDetailsDto;
import com.clusterjam.catalog.interfaces.http.common.security.InternalApiKeyFilter;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class OpenApiConfiguration {

    private static final String USER_BEARER = "supabaseBearer";
    private static final String INTERNAL_API_KEY = "internalApiKey";
    private static final String API_PREFIX = "/api/v1/";
    private static final String INTERNAL_PREFIX = "/api/v1/internal/";
    private static final String PROBLEM_SCHEMA_REF = "#/components/schemas/ProblemDetails";

    @Bean
    OpenAPI catalogOpenApi() {
        Components components = new Components()
            .addSecuritySchemes(USER_BEARER, bearer("Supabase access token."))
            .addSecuritySchemes(INTERNAL_API_KEY,
                apiKey("Shared API key sent in X-Api-Key for internal service calls."))
            .addResponses("CatalogConflict", problem("Duplicate SKU or combination, or invalid state transition."))
            .addResponses("CatalogStaleRevision", problem("The validator does not match the current revision."))
            .addResponses("CatalogMissingRevision", problem("A current strong ETag is required in If-Match."));
        ModelConverters.getInstance(true).read(ProblemDetailsDto.class).forEach(components::addSchemas);
        return new OpenAPI()
            .info(new Info()
                .title("Cluster JAM Catalog Service")
                .version("1.0.0")
                .description("HTTP API for the Cluster JAM catalog and inventory service."))
            .servers(List.of(new Server().url("/")))
            .tags(List.of(new Tag().name("Health").description("Technical health checks.")))
            .components(components);
    }

    @Bean
    OpenApiCustomizer commonProblemResponse() {
        return api -> api.getPaths().forEach((route, path) -> path.readOperations().forEach(operation -> {
            if (route.startsWith(API_PREFIX)) {
                String scheme = route.startsWith(INTERNAL_PREFIX) ? INTERNAL_API_KEY : USER_BEARER;
                operation.addSecurityItem(new SecurityRequirement().addList(scheme));
            }
            operation.getResponses().putIfAbsent("default", problem("RFC 9457 Problem Details."));
        }));
    }

    private ApiResponse problem(String description) {
        return new ApiResponse().description(description)
            .content(new Content().addMediaType(
                org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                new MediaType().schema(new Schema<>().$ref(PROBLEM_SCHEMA_REF))));
    }

    private SecurityScheme bearer(String description) {
        return new SecurityScheme().type(SecurityScheme.Type.HTTP)
            .scheme("bearer")
            .bearerFormat("JWT")
            .description(description);
    }

    private SecurityScheme apiKey(String description) {
        return new SecurityScheme().type(SecurityScheme.Type.APIKEY)
            .in(SecurityScheme.In.HEADER)
            .name(InternalApiKeyFilter.HEADER)
            .description(description);
    }
}
