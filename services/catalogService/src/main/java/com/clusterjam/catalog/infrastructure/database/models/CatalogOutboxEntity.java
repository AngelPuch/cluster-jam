package com.clusterjam.catalog.infrastructure.database.models;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(schema = "app", name = "outbox_catalogo")
public class CatalogOutboxEntity {

    public static final String STATE_PENDING = "PENDING";
    public static final String STATE_PUBLISHED = "PUBLISHED";

    @Id
    private UUID id;

    @Column(name = "exchange", nullable = false, length = 80)
    private String exchange;

    @Column(name = "routing_key", nullable = false, length = 120)
    private String routingKey;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "cuerpo", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> body;

    @Column(name = "estado", nullable = false, length = 16)
    private String status = STATE_PENDING;

    @Column(name = "creado_en", insertable = false, updatable = false, nullable = false)
    private Instant createdAt;

    @Column(name = "publicado_en")
    private Instant publishedAt;

    protected CatalogOutboxEntity() {
    }

    public CatalogOutboxEntity(UUID id, String exchange, String routingKey, Map<String, Object> body) {
        this.id = id;
        this.exchange = exchange;
        this.routingKey = routingKey;
        this.body = body;
        this.status = STATE_PENDING;
    }
}
