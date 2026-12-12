package io.orderflow.common.web;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import reactor.core.publisher.Mono;

import static io.orderflow.common.web.CorrelationId.HEADER;
import static io.orderflow.common.web.CorrelationId.KEY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CorrelationIdTest {
    @Test
    void registersAutoConfigurationWithSpringBoot() {
        var imports = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader());
        assertTrue(imports.getCandidates().contains(CorrelationIdAutoConfiguration.class.getName()));
    }

    @Test
    void forwardsIdFromServletToBootRestClientAndReturnsItToCaller() throws Exception {
        try (var context = new AnnotationConfigWebApplicationContext()) {
            context.setServletContext(new MockServletContext());
            context.register(CorrelationIdAutoConfiguration.class, RestClientAutoConfiguration.class);
            context.refresh();
            var filter = context.getBean(CorrelationIdFilter.class);
            var outgoing = new MockClientHttpRequest();
            outgoing.setResponse(new MockClientHttpResponse(new byte[0], HttpStatus.NO_CONTENT));
            var client = context.getBean(RestClient.Builder.class)
                    .requestFactory((uri, method) -> outgoing).build();
            var request = new MockHttpServletRequest();
            request.addHeader(HEADER, "order-42.v1");
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> {
                assertEquals("order-42.v1", MDC.get(KEY));
                client.get().uri("http://inventory.test/stock").header(HEADER, "other")
                        .retrieve().toBodilessEntity();
            });
            assertEquals(List.of("order-42.v1"), outgoing.getHeaders().get(HEADER));
            assertEquals("order-42.v1", response.getHeader(HEADER));
            assertNull(MDC.get(KEY));
        }
    }

    @Test
    void generatedIdReachesSecondServiceAndIsNotReusedForBackgroundCalls() throws Exception {
        var builder = RestClient.builder();
        new CorrelationIdAutoConfiguration.ServletConfiguration().correlationIdCustomizer().customize(builder);
        var outgoing = new MockClientHttpRequest();
        outgoing.setResponse(new MockClientHttpResponse(new byte[0], HttpStatus.NO_CONTENT));
        var client = builder.requestFactory((uri, method) -> outgoing).build();
        var first = new MockHttpServletResponse();
        new CorrelationIdFilter().doFilter(new MockHttpServletRequest(), first, (req, res) ->
                client.get().uri("http://inventory.test/stock").retrieve().toBodilessEntity());

        String id = first.getHeader(HEADER);
        assertEquals(UUID.fromString(id).toString(), id);
        var downstream = new MockHttpServletRequest();
        downstream.addHeader(HEADER, outgoing.getHeaders().getFirst(HEADER));
        var second = new MockHttpServletResponse();
        new CorrelationIdFilter().doFilter(downstream, second, (req, res) -> assertEquals(id, MDC.get(KEY)));
        assertEquals(id, second.getHeader(HEADER));

        var background = new MockClientHttpRequest();
        background.setResponse(new MockClientHttpResponse(new byte[0], HttpStatus.NO_CONTENT));
        builder.requestFactory((uri, method) -> background).build()
                .get().uri("http://inventory.test/stock").retrieve().toBodilessEntity();
        String newId = background.getHeaders().getFirst(HEADER);
        assertEquals(UUID.fromString(newId).toString(), newId);
        assertNotEquals(id, newId);
    }

    @Test
    void generatesFreshIdsForMissingInvalidOrAmbiguousHeaders() throws Exception {
        var filter = new CorrelationIdFilter();
        String previous = null;
        for (var values : List.of(List.<String>of(), List.of(" "), List.of("a\rb"), List.of("x".repeat(129)),
                List.of("one", "two"))) {
            var request = new MockHttpServletRequest();
            values.forEach(value -> request.addHeader(HEADER, value));
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> assertEquals(req.getAttribute(KEY), MDC.get(KEY)));
            String id = response.getHeader(HEADER);
            assertEquals(UUID.fromString(id).toString(), id);
            assertNotEquals(previous, id);
            previous = id;
            assertNull(MDC.get(KEY));
        }
    }

    @Test
    void restoresOuterContextEvenWhenRequestFails() {
        var request = new MockHttpServletRequest();
        request.addHeader(HEADER, "inner");
        var response = new MockHttpServletResponse();
        try (var ignored = MDC.putCloseable(KEY, "outer")) {
            assertThrows(IllegalStateException.class, () ->
                    new CorrelationIdFilter().doFilter(request, response, (req, res) -> {
                        assertEquals("inner", MDC.get(KEY));
                        throw new IllegalStateException();
                    }));
            assertEquals("outer", MDC.get(KEY));
            assertEquals("inner", response.getHeader(HEADER));
        }
    }

    @Test
    void reactiveGatewayForwardsOneIdAndReplacesDuplicateResponseHeaders() {
        var input = MockServerHttpRequest.get("/orders").header(HEADER, "one", "two").build();
        var exchange = MockServerWebExchange.from(input);
        new CorrelationIdWebFilter().filter(exchange, next -> Mono.deferContextual(context -> {
            String id = context.get(KEY);
            assertEquals(UUID.fromString(id).toString(), id);
            assertEquals(List.of(id), next.getRequest().getHeaders().get(HEADER));
            next.getResponse().getHeaders().add(HEADER, "downstream");
            return next.getResponse().setComplete().then(Mono.fromRunnable(() ->
                    assertEquals(List.of(id), next.getResponse().getHeaders().get(HEADER))));
        })).block();
    }
}
