package io.orderflow.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.orderflow.common.web.ApiProblemType;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public final class GatewayProblems {
    private final ObjectMapper mapper;

    public GatewayProblems(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public Mono<Void> write(ServerWebExchange exchange, HttpStatus status, String detail) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        var type = new ApiProblemType(status.name(), status, status.getReasonPhrase());
        var problem = type.create(detail, exchange.getRequest().getURI());
        return response.writeWith(Mono.fromCallable(() ->
                response.bufferFactory().wrap(mapper.writeValueAsBytes(problem))));
    }
}
