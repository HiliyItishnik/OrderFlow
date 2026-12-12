package io.orderflow.common.events;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Transport-independent event metadata and a typed payload.
 * Reuse the original envelope on retries to preserve event identity and time.
 */
public record EventEnvelope<T>(
        UUID eventId,
        String eventType,
        int eventVersion,
        String aggregateId,
        String correlationId,
        Instant occurredAt,
        T payload) {

    private static final Pattern CORRELATION_ID = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("eventType is required");
        }
        if (eventVersion < 1) {
            throw new IllegalArgumentException("eventVersion must be positive");
        }
        if (aggregateId == null || aggregateId.isBlank()) {
            throw new IllegalArgumentException("aggregateId is required");
        }
        if (correlationId == null || !CORRELATION_ID.matcher(correlationId).matches()) {
            throw new IllegalArgumentException("Invalid correlationId");
        }
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(payload, "payload");
    }

    public static <T> EventEnvelope<T> create(String eventType, int eventVersion, String aggregateId,
            String correlationId, T payload) {
        return new EventEnvelope<>(UUID.randomUUID(), eventType, eventVersion, aggregateId,
                correlationId, Instant.now(), payload);
    }
}
