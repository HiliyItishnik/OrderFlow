package io.orderflow.common.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class GlobalExceptionHandlerTest {
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void returnsPublicDetailsWithoutQueryParameters() throws Exception {
        var body = check(get("/orders/42?token=secret"), 404, "ORDER_NOT_FOUND");
        assertEquals("/problems/order-not-found", body.path("type").asText());
        assertEquals("Order not found", body.path("title").asText());
        assertEquals("Заказ не найден.", body.path("detail").asText());
        assertEquals("/orders/42", body.path("instance").asText());
    }

    @Test
    void preservesAllowedMethods() throws Exception {
        check(post("/orders/42"), 405, "METHOD_NOT_ALLOWED");
    }

    @Test
    void malformedJsonIsAClientError() throws Exception {
        check(post("/orders").contentType(MediaType.APPLICATION_JSON).content("{secret"), 400, "BAD_REQUEST");
    }

    @Test
    void preservesSpringStatusWithoutExposingReason() throws Exception {
        check(get("/unavailable"), 503, "SERVICE_UNAVAILABLE");
    }

    @Test
    void preservesAnnotatedExceptionStatus() throws Exception {
        check(get("/conflict"), 409, "CONFLICT");
    }

    @Test
    void unsupportedContentTypeKeepsAcceptHeader() throws Exception {
        var response = mvc.perform(post("/orders").contentType(MediaType.TEXT_PLAIN).content("secret"))
                .andReturn().getResponse();
        assertEquals(415, response.getStatus());
        assertTrue(response.getHeader("Accept").contains("application/json"));
    }

    @Test
    void hidesUnexpectedExceptionDetails() throws Exception {
        check(get("/failure"), 500, "INTERNAL_SERVER_ERROR");
    }

    private JsonNode check(RequestBuilder request, int status, String code) throws Exception {
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(status, response.getStatus());
        assertEquals("application/problem+json", response.getContentType());
        if (status == 405) {
            assertTrue(response.getHeader("Allow").contains("GET"));
        }
        var body = new ObjectMapper().readTree(response.getContentAsByteArray());
        assertEquals(status, body.path("status").asInt());
        assertEquals(code, body.path("code").asText());
        assertFalse(body.toString().contains("secret"));
        assertFalse(body.has("trace"));
        return body;
    }

    @ResponseStatus(HttpStatus.CONFLICT)
    static class ConflictException extends RuntimeException {
    }

    @RestController
    static class TestController {
        @GetMapping("/orders/42")
        void missingOrder() {
            var type = new ApiProblemType("ORDER_NOT_FOUND", HttpStatus.NOT_FOUND, "Order not found");
            throw new ApiException(type, "Заказ не найден.");
        }

        @PostMapping("/orders")
        void create(@RequestBody JsonNode order) {
        }

        @GetMapping("/unavailable")
        void unavailable() {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "secret");
        }

        @GetMapping("/failure")
        void failure() {
            throw new IllegalStateException("secret");
        }

        @GetMapping("/conflict")
        void conflict() {
            throw new ConflictException();
        }
    }
}
