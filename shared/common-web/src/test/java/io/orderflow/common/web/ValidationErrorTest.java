package io.orderflow.common.web;

import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class ValidationErrorTest {
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void reportsNestedFieldsAndMultipleReasonsWithoutRejectedValues() throws Exception {
        var errors = validate(post("/orders").contentType(MediaType.APPLICATION_JSON).content("""
                {"email":"secret","items":[{"quantity":0}]}
                """));
        assertEquals(mapper.readTree("""
                [
                  {"field":"email","message":"Минимум 10 символов."},
                  {"field":"email","message":"Некорректный адрес."},
                  {"field":"items[0].quantity","message":"Количество должно быть положительным."}
                ]
                """), errors);
    }

    @Test
    void usesExternalNamesForQueryAndPathParameters() throws Exception {
        var errors = validate(get("/orders/0?limit=0"));
        assertEquals(mapper.readTree("""
                [
                  {"field":"id","message":"Invalid ID"},
                  {"field":"limit","message":"Invalid limit"}
                ]
                """), errors);
    }

    @Test
    void reportsMissingParameter() throws Exception {
        var errors = validate(get("/orders/1"));
        assertEquals("limit", errors.get(0).path("field").asText());
        assertEquals("Обязательный параметр отсутствует.", errors.get(0).path("message").asText());
    }

    @Test
    void reportsMissingHeader() throws Exception {
        var errors = validate(get("/header"));
        assertEquals("X-Client", errors.get(0).path("field").asText());
        assertEquals("Обязательный заголовок отсутствует.", errors.get(0).path("message").asText());
    }

    @Test
    void hidesConversionFailureDetails() throws Exception {
        var errors = validate(get("/orders/1?limit=secret"));
        assertEquals("limit", errors.get(0).path("field").asText());
        assertEquals("Неверный формат значения.", errors.get(0).path("message").asText());
    }

    @Test
    void preservesServerFailureForInvalidReturnValue() throws Exception {
        var response = mvc.perform(get("/invalid-result")).andReturn().getResponse();
        assertEquals(500, response.getStatus());
        var body = mapper.readTree(response.getContentAsByteArray());
        assertEquals("INTERNAL_SERVER_ERROR", body.path("code").asText());
        assertFalse(body.has("errors"));
        assertFalse(body.toString().contains("secret"));
    }

    private JsonNode validate(RequestBuilder request) throws Exception {
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(400, response.getStatus());
        assertEquals("application/problem+json", response.getContentType());
        var body = mapper.readTree(response.getContentAsByteArray());
        assertEquals(400, body.path("status").asInt());
        assertEquals("VALIDATION_FAILED", body.path("code").asText());
        assertEquals("/problems/validation-failed", body.path("type").asText());
        assertFalse(body.toString().contains("secret"));
        return body.path("errors");
    }

    record Order(
            @Email(message = "Некорректный адрес.") @Size(min = 10, message = "Минимум 10 символов.") String email,
            @Valid List<Item> items) {}

    record Item(@Positive(message = "Количество должно быть положительным.") int quantity) {}

    @RestController
    static class TestController {
        @PostMapping("/orders")
        void create(@Valid @RequestBody Order order) {
        }

        @GetMapping("/orders/{id}")
        void find(@PathVariable("id") @Positive(message = "Invalid ID") long orderId,
                @RequestParam("limit") @Positive(message = "Invalid limit") int size) {
        }

        @GetMapping("/invalid-result")
        @NotBlank(message = "secret")
        String invalidResult() {
            return "";
        }

        @GetMapping("/header")
        void header(@RequestHeader("X-Client") String client) {
        }
    }
}
