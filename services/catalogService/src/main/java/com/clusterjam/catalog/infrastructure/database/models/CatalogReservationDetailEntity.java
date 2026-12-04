package com.clusterjam.catalog.infrastructure.database.models;

import java.io.Serializable;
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
@Table(schema = "app", name = "detalle_reserva")
public class CatalogReservationDetailEntity {

    @EmbeddedId
    private Key id;

    @Column(name = "cantidad", nullable = false)
    private int quantity;

    @Column(name = "precio_base_centavos", nullable = false)
    private long basePriceCents;

    protected CatalogReservationDetailEntity() {
    }

    public CatalogReservationDetailEntity(UUID reservationId, UUID variantId, int quantity, long basePriceCents) {
        this.id = new Key(reservationId, variantId);
        this.quantity = quantity;
        this.basePriceCents = basePriceCents;
    }

    public UUID variantId() {
        return id.variantId;
    }

    public int quantity() {
        return quantity;
    }

    @Embeddable
    public static class Key implements Serializable {

        @Column(name = "reserva_id", nullable = false)
        private UUID reservationId;

        @Column(name = "variante_id", nullable = false)
        private UUID variantId;

        protected Key() {
        }

        public Key(UUID reservationId, UUID variantId) {
            this.reservationId = reservationId;
            this.variantId = variantId;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Key that)) {
                return false;
            }
            return Objects.equals(reservationId, that.reservationId)
                && Objects.equals(variantId, that.variantId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(reservationId, variantId);
        }
    }
}
