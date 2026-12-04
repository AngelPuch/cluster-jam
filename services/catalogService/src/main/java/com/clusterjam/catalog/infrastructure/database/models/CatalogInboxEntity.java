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

@Entity
@Immutable
@Table(schema = "app", name = "inbox_catalogo")
public class CatalogInboxEntity {

    @EmbeddedId
    private Key id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "resultado_id", nullable = false)
    private UUID resultId;

    @Column(name = "procesado_en", insertable = false, updatable = false, nullable = false)
    private Instant processedAt;

    protected CatalogInboxEntity() {
    }

    @Embeddable
    public static class Key implements Serializable {

        @Column(name = "consumidor", nullable = false, length = 100)
        private String consumer;

        @Column(name = "message_id", nullable = false)
        private UUID messageId;

        protected Key() {
        }

        public Key(String consumer, UUID messageId) {
            this.consumer = consumer;
            this.messageId = messageId;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Key that)) {
                return false;
            }
            return Objects.equals(consumer, that.consumer)
                && Objects.equals(messageId, that.messageId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(consumer, messageId);
        }
    }
}
