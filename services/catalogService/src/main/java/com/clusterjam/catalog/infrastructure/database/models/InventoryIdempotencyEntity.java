package com.clusterjam.catalog.infrastructure.database.models;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@Table(schema = "app", name = "idempotencia_ajuste")
public class InventoryIdempotencyEntity {

    @EmbeddedId
    private Key id;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "solicitud_hash", nullable = false, length = 64, columnDefinition = "char(64)")
    private String requestHash;

    @Column(name = "movimiento_id", nullable = false)
    private UUID movementId;

    @Column(name = "creado_en", insertable = false, updatable = false, nullable = false)
    private Instant createdAt;

    protected InventoryIdempotencyEntity() {
    }

    public String requestHash() {
        return requestHash;
    }

    public UUID movementId() {
        return movementId;
    }

    @Embeddable
    public static class Key implements Serializable {

        @Column(name = "actor_ref", nullable = false)
        private UUID actorRef;

        @Column(name = "operacion", nullable = false, length = 40)
        private String operation;

        @Column(name = "clave", nullable = false)
        private UUID key;

        protected Key() {
        }

        public Key(UUID actorRef, String operation, UUID key) {
            this.actorRef = actorRef;
            this.operation = operation;
            this.key = key;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Key that)) {
                return false;
            }
            return Objects.equals(actorRef, that.actorRef)
                && Objects.equals(operation, that.operation)
                && Objects.equals(key, that.key);
        }

        @Override
        public int hashCode() {
            return Objects.hash(actorRef, operation, key);
        }
    }
}
