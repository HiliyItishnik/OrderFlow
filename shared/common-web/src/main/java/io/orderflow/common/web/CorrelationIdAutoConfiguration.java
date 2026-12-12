package io.orderflow.common.web;

import java.util.List;

import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@AutoConfiguration
public class CorrelationIdAutoConfiguration {
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class ServletConfiguration {
        @Bean
        CorrelationIdFilter correlationIdFilter() {
            return new CorrelationIdFilter();
        }

        @Bean
        RestClientCustomizer correlationIdCustomizer() {
            return builder -> builder.requestInterceptor((request, body, execution) -> {
                var headers = request.getHeaders();
                String id = MDC.get(CorrelationId.KEY);
                headers.set(CorrelationId.HEADER, CorrelationId.resolve(
                        id == null ? headers.get(CorrelationId.HEADER) : List.of(id)));
                return execution.execute(request, body);
            });
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
    static class ReactiveConfiguration {
        @Bean
        CorrelationIdWebFilter correlationIdWebFilter() {
            return new CorrelationIdWebFilter();
        }
    }
}
