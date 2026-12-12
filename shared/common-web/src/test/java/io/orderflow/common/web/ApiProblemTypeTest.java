package io.orderflow.common.web;

import java.io.IOException;
import java.net.URI;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.http.MockHttpOutputMessage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ApiProblemTypeTest {
    private static final ApiProblemType NOT_FOUND =
            new ApiProblemType("ORDER_NOT_FOUND", HttpStatus.NOT_FOUND, "Order not found");

    @Test
    void writesProblemJsonWithTopLevelCodeAndOnlyTheEncodedPath() throws IOException {
        var uri = URI.create("https://example.test/api/orders/a%2Fb?token=secret#fragment");
        var problem = NOT_FOUND.create("Заказ не найден.", uri);
        var converter = new MappingJackson2HttpMessageConverter();
        var output = new MockHttpOutputMessage();
        converter.write(problem, MediaType.APPLICATION_PROBLEM_JSON, output);

        var mapper = converter.getObjectMapper();
        var expected = mapper.readTree("""
                {
                  "type": "/problems/order-not-found",
                  "title": "Order not found",
                  "status": 404,
                  "detail": "Заказ не найден.",
                  "instance": "/api/orders/a%2Fb",
                  "code": "ORDER_NOT_FOUND"
                }
                """);
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, output.getHeaders().getContentType());
        assertEquals(expected, mapper.readTree(output.getBodyAsBytes()));
    }

    @Test
    void keepsRequestSpecificPropertiesSeparate() {
        var first = NOT_FOUND.create("Missing order 1", URI.create("/orders/1"));
        first.setProperty("requestId", "first");
        var second = NOT_FOUND.create("Missing order 2", URI.create("/orders/2"));

        assertEquals(URI.create("/orders/1"), first.getInstance());
        assertEquals(URI.create("/orders/2"), second.getInstance());
        assertEquals(Map.of("code", "ORDER_NOT_FOUND"), second.getProperties());
    }

    @Test
    void supportsServerErrorsWithRootRelativeRequestPaths() {
        var unavailable = new ApiProblemType(
                "SERVICE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE, "Service unavailable");
        var problem = unavailable.create("Try again later.", URI.create("/api/orders?sort=date"));

        assertEquals(503, problem.getStatus());
        assertEquals(URI.create("/problems/service-unavailable"), problem.getType());
        assertEquals(URI.create("/api/orders"), problem.getInstance());
    }

    @Test
    void rejectsInvalidMetadataAndUnsafePaths() {
        assertThrows(IllegalArgumentException.class, () -> new ApiProblemType("BAD", HttpStatus.OK, "Bad"));
        assertThrows(IllegalArgumentException.class, () -> new ApiProblemType("../", HttpStatus.BAD_REQUEST, "Bad"));
        assertThrows(IllegalArgumentException.class, () -> NOT_FOUND.create("Missing", URI.create("orders/1")));
        assertThrows(IllegalArgumentException.class, () -> NOT_FOUND.create("Missing", URI.create("https://a//b")));
    }
}
