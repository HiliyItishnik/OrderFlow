package io.orderflow.common.events;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EventEnvelopeTest {
    private final JsonMapper mapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();
    private final TypeReference<EventEnvelope<OrderCreated>> type = new TypeReference<>() {};

    private record OrderCreated(String orderId) {}

    @Test
    void preservesWireFormatAndTypedPayloadAcrossRedelivery() throws Exception {
        String json = """
                {
                  "eventId": "cda90608-e865-4b71-9c55-3ffae7e36d25",
                  "eventType": "OrderCreated",
                  "eventVersion": 1,
                  "aggregateId": "order-1001",
                  "correlationId": "request-505",
                  "occurredAt": "2026-12-12T10:00:00Z",
                  "payload": {"orderId":"order-1001"}
                }
                """;
        var event = mapper.readValue(json, type);
        assertEquals(new OrderCreated("order-1001"), event.payload());
        assertEquals(Instant.parse("2026-12-12T10:00:00Z"), event.occurredAt());
        var encoded = mapper.writeValueAsBytes(event);
        assertEquals(mapper.readTree(json), mapper.readTree(encoded));
        assertEquals(event, mapper.readValue(encoded, type));
    }

    @Test
    void preservesSubsecondTimestampAndNormalizesOffsetToUtc() throws Exception {
        var event = EventEnvelope.create("OrderCreated", 1, "42", "req", new OrderCreated("42"));
        ObjectNode json = mapper.valueToTree(event);
        json.put("occurredAt", "2026-12-13T03:00:00.123456789+03:00");
        var decoded = mapper.readValue(json.toString(), type);
        assertEquals("2026-12-13T00:00:00.123456789Z", mapper.valueToTree(decoded).get("occurredAt").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"eventId", "eventType", "eventVersion", "aggregateId", "correlationId",
        "occurredAt", "payload"})
    void rejectsIncompleteJsonInsteadOfGeneratingReplacementMetadata(String field) {
        var event = EventEnvelope.create("OrderCreated", 1, "42", "req", new OrderCreated("42"));
        ObjectNode json = mapper.valueToTree(event);
        json.remove(field);
        assertThrows(JsonMappingException.class, () -> mapper.readValue(json.toString(), type));
    }

    @Test
    void distinctEventsCanShareACorrelationId() {
        var first = EventEnvelope.create("OrderCreated", 1, "42", "req.1", new OrderCreated("42"));
        var next = EventEnvelope.create("OrderConfirmed", 2, "42", first.correlationId(), "confirmed");
        assertNotEquals(first.eventId(), next.eventId());
        assertEquals("req.1", next.correlationId());
        assertEquals("42", next.aggregateId());
        assertEquals(2, next.eventVersion());
    }

    @Test
    void rejectsInvalidMetadata() {
        assertThrows(IllegalArgumentException.class, () -> EventEnvelope.create(" ", 1, "42", "req", "data"));
        assertThrows(IllegalArgumentException.class, () -> EventEnvelope.create("Event", 0, "42", "req", "data"));
        assertThrows(IllegalArgumentException.class, () -> EventEnvelope.create("Event", 1, "", "req", "data"));
        assertThrows(IllegalArgumentException.class, () -> EventEnvelope.create("Event", 1, "42", "a\nb", "data"));
        assertThrows(IllegalArgumentException.class, () ->
                EventEnvelope.create("Event", 1, "42", "a".repeat(129), "data"));
    }

    @Test
    void rejectsMissingIdentityTimestampOrPayload() {
        assertThrows(NullPointerException.class, () ->
                new EventEnvelope<>(null, "Event", 1, "42", "req", Instant.now(), "data"));
        assertThrows(NullPointerException.class, () ->
                new EventEnvelope<>(UUID.randomUUID(), "Event", 1, "42", "req", null, "data"));
        assertThrows(NullPointerException.class, () -> EventEnvelope.create("Event", 1, "42", "req", null));
    }
}
