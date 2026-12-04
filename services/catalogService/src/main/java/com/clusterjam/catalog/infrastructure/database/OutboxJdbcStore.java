package com.clusterjam.catalog.infrastructure.database;

import java.util.Optional;
import java.util.UUID;

import com.clusterjam.catalog.application.outbox.OutboxEvent;
import com.clusterjam.catalog.application.ports.OutboxStore;
import com.clusterjam.catalog.infrastructure.database.models.CatalogOutboxEntity;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.stereotype.Repository;

/**
 * Retains native PostgreSQL SQL intentionally instead of migrating to JPA/Hibernate:
 * 1) {@link #nextPending()} relies on PostgreSQL's {@code FOR NO KEY UPDATE SKIP LOCKED} lock mode
 *    (standard JPA {@code PESSIMISTIC_WRITE} emits {@code FOR UPDATE}, which blocks {@code FOR KEY SHARE}
 *    checks on foreign keys referencing {@code app.outbox_catalogo}) and native JSONB operators
 *    ({@code cuerpo::text}, {@code cuerpo->>'orderId'}).
 * 2) {@link #markPublished(UUID)} performs an atomic conditional update stamped with PostgreSQL
 *    wall-clock {@code clock_timestamp()} after RabbitMQ publisher confirmation.
 */
@Repository
public class OutboxJdbcStore implements OutboxStore {

    private static final String SELECT_NEXT_PENDING = """
        SELECT id, exchange, routing_key, cuerpo::text AS body, cuerpo->>'orderId' AS order_id
        FROM app.outbox_catalogo
        WHERE estado = ?
        ORDER BY creado_en, id
        LIMIT 1 FOR NO KEY UPDATE SKIP LOCKED
        """;

    private static final String UPDATE_MARK_PUBLISHED = """
        UPDATE app.outbox_catalogo
        SET estado = ?, publicado_en = clock_timestamp()
        WHERE id = ? AND estado = ?
        """;

    private final JdbcOperations jdbc;

    public OutboxJdbcStore(JdbcOperations jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<OutboxEvent> nextPending() {
        // Native SQL required for FOR NO KEY UPDATE SKIP LOCKED and JSONB extraction (see class javadoc).
        return jdbc.query(SELECT_NEXT_PENDING, (row, index) -> new OutboxEvent(
                row.getObject("id", UUID.class),
                UUID.fromString(row.getString("order_id")),
                row.getString("exchange"),
                row.getString("routing_key"),
                row.getString("body")),
            CatalogOutboxEntity.STATE_PENDING).stream().findFirst();
    }

    @Override
    public void markPublished(UUID messageId) {
        // Native SQL required to stamp real PostgreSQL wall-clock clock_timestamp() atomically.
        int changed = jdbc.update(UPDATE_MARK_PUBLISHED,
            CatalogOutboxEntity.STATE_PUBLISHED, messageId, CatalogOutboxEntity.STATE_PENDING);
        if (changed != 1) {
            throw new IllegalStateException("Outbox row changed unexpectedly");
        }
    }
}
