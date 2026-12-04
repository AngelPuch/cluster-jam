package com.clusterjam.catalog.infrastructure.database;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ResultMessage;
import com.clusterjam.catalog.infrastructure.database.models.CatalogOutboxEntity;
import jakarta.persistence.EntityManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

final class ReservationPersistenceSupport {

    // Native PostgreSQL clock_timestamp() is retained because CURRENT_TIMESTAMP stays frozen at
    // transaction start while JVM Instant.now() can drift across nodes; reservation deadlines must
    // be evaluated against real PostgreSQL wall-clock time after waiting for row locks.
    private static final String QUERY_CLOCK_TIMESTAMP = "SELECT clock_timestamp()";
    private static final TypeReference<Map<String, Object>> JSON_OBJECT_TYPE = new TypeReference<>() {
    };

    private ReservationPersistenceSupport() {
    }

    static Instant databaseNow(EntityManager entities) {
        Object result = entities.createNativeQuery(QUERY_CLOCK_TIMESTAMP).getSingleResult();
        return switch (result) {
            case Instant instant -> instant;
            case OffsetDateTime offsetDateTime -> offsetDateTime.toInstant();
            case Timestamp timestamp -> timestamp.toInstant();
            default -> throw new IllegalStateException("Unexpected PostgreSQL clock_timestamp() value");
        };
    }

    static void persistOutboxResult(
        EntityManager entities,
        JsonMapper json,
        UUID eventId,
        UUID orderId,
        String type,
        Instant now,
        Object data
    ) {
        var message = new ResultMessage(eventId, type, orderId, now, data);
        Map<String, Object> payload = json.readValue(json.writeValueAsString(message), JSON_OBJECT_TYPE);
        entities.persist(new CatalogOutboxEntity(eventId, ReservationMessages.EVENTS_EXCHANGE, type, payload));
        entities.flush();
    }
}
