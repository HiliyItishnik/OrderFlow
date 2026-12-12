package io.orderflow.common.web;

import java.util.List;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnWebApplication
@ConditionalOnClass(GlobalOpenApiCustomizer.class)
@ConditionalOnProperty(name = "springdoc.api-docs.enabled", matchIfMissing = true)
public class OpenApiAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    OpenAPI orderFlowOpenApi(
            @Value("${orderflow.openapi.title:${spring.application.name:OrderFlow} API}") String title,
            @Value("${orderflow.openapi.version:v1}") String version) {
        var bearer = new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT");
        var components = new Components()
                .addSecuritySchemes("bearerAuth", bearer)
                .addSchemas("ApiProblem", problemSchema());
        return new OpenAPI().info(new Info().title(title).version(version)).components(components);
    }

    @Bean
    GlobalOpenApiCustomizer orderFlowCorrelationHeaders() {
        return api -> {
            if (api.getPaths() != null) {
                api.getPaths().values().forEach(path -> path.readOperations().forEach(this::addHeaders));
            }
        };
    }

    private void addHeaders(Operation operation) {
        if (operation.getParameters() == null || operation.getParameters().stream().noneMatch(parameter ->
                "header".equals(parameter.getIn()) && CorrelationId.HEADER.equalsIgnoreCase(parameter.getName()))) {
            operation.addParametersItem(new HeaderParameter().name(CorrelationId.HEADER).required(false)
                    .description("Идентификатор запроса. При отсутствии сервер создаст UUID.")
                    .schema(new StringSchema().pattern(CorrelationId.VALID.pattern())));
        }
        if (operation.getResponses() != null) {
            operation.getResponses().values().forEach(response -> {
                if (response.get$ref() == null && (response.getHeaders() == null
                        || response.getHeaders().keySet().stream().noneMatch(CorrelationId.HEADER::equalsIgnoreCase))) {
                    response.addHeaderObject(CorrelationId.HEADER, new Header()
                            .description("Идентификатор обработанного запроса").schema(new StringSchema()));
                }
            });
        }
    }

    private ObjectSchema problemSchema() {
        var error = new ObjectSchema();
        error.addProperty("field", new StringSchema());
        error.addProperty("message", new StringSchema());
        error.setRequired(List.of("field", "message"));

        var problem = new ObjectSchema();
        problem.addProperty("type", new StringSchema().format("uri-reference"));
        problem.addProperty("title", new StringSchema());
        problem.addProperty("status", new IntegerSchema());
        problem.addProperty("detail", new StringSchema());
        problem.addProperty("instance", new StringSchema().format("uri-reference"));
        problem.addProperty("code", new StringSchema());
        problem.addProperty("errors", new ArraySchema().items(error));
        problem.setRequired(List.of("type", "title", "status", "detail", "instance", "code"));
        return problem;
    }
}
