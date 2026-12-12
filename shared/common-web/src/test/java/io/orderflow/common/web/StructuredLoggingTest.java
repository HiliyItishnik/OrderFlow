package io.orderflow.common.web;

import java.time.Duration;
import java.util.ArrayList;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.reactor.ReactorAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(OutputCaptureExtension.class)
class StructuredLoggingTest {
    @Test
    void writesOneJsonLinePerEventAcrossServletAndReactiveRequests(CapturedOutput output) throws Exception {
        var worker = Schedulers.newSingle("logging-test");
        try (var context = new SpringApplicationBuilder(ReactorAutoConfiguration.class)
                .web(WebApplicationType.NONE)
                .logStartupInfo(false)
                .run("--spring.application.name=order-service")) {
            var log = LoggerFactory.getLogger("orderflow.probe");
            var request = new MockHttpServletRequest();
            request.addHeader(CorrelationId.HEADER, "mvc-1");
            new CorrelationIdFilter().doFilter(request, new MockHttpServletResponse(), (req, res) ->
                    log.atInfo().addKeyValue("orderId", 42).log("Заказ \"42\"\nсоздан"));
            log.info("outside request");

            var input = MockServerHttpRequest.get("/orders").header(CorrelationId.HEADER, "reactive-2").build();
            new CorrelationIdWebFilter().filter(MockServerWebExchange.from(input), exchange ->
                    Mono.just(1).publishOn(worker).doOnNext(value -> log.info("forwarded")).then())
                    .block(Duration.ofSeconds(5));
            Mono.fromRunnable(() -> log.error("failed", new IllegalStateException("test failure")))
                    .subscribeOn(worker).block(Duration.ofSeconds(5));
        } finally {
            worker.dispose();
            Hooks.disableAutomaticContextPropagation();
        }

        var mapper = new ObjectMapper();
        var events = new ArrayList<JsonNode>();
        for (String line : output.getOut().lines().filter(s -> s.contains("orderflow.probe")).toList()) {
            var event = mapper.readTree(line);
            assertEquals("order-service", event.path("service").asText());
            assertEquals("orderflow.probe", event.path("logger_name").asText());
            assertTrue(event.hasNonNull("@timestamp"));
            assertTrue(event.hasNonNull("thread_name"));
            events.add(event);
        }
        assertEquals(4, events.size());
        assertEquals("mvc-1", events.get(0).path("correlationId").asText());
        assertEquals("INFO", events.get(0).path("level").asText());
        assertEquals(42, events.get(0).path("orderId").asInt());
        assertEquals("Заказ \"42\"\nсоздан", events.get(0).path("message").asText());
        assertFalse(events.get(1).has("correlationId"));
        assertEquals("reactive-2", events.get(2).path("correlationId").asText());
        assertFalse(events.get(3).has("correlationId"));
        assertEquals("ERROR", events.get(3).path("level").asText());
        assertTrue(events.get(3).path("stack_trace").asText().contains("IllegalStateException"));
    }

    @Test
    void respectsApplicationOverrides() {
        var environment = new MockEnvironment().withProperty("logging.structured.format.console", "ecs");
        new LoggingEnvironmentPostProcessor().postProcessEnvironment(environment, null);
        assertEquals("ecs", environment.getProperty("logging.structured.format.console"));
        assertEquals("orderflow", environment.getProperty("logging.structured.json.add.service"));
    }
}
