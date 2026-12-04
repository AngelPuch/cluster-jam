package com.clusterjam.catalog.infrastructure.database.models;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(schema = "app", name = "reserva")
public class CatalogReservationEntity {

    public static final String STATE_ACTIVE = "ACTIVA";
    public static final String STATE_CONFIRMED = "CONFIRMADA";
    public static final String STATE_RELEASED = "LIBERADA";
    public static final String STATE_EXPIRED = "EXPIRADA";
    public static final String STATE_CONSUMED = "CONSUMIDA";

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "estado", nullable = false, length = 16)
    private String status = STATE_ACTIVE;

    @Column(name = "creado_en", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expira_en", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "payment_id")
    private UUID paymentId;

    @Column(name = "ultimo_evento_id")
    private UUID lastEventId;

    protected CatalogReservationEntity() {
    }

    public CatalogReservationEntity(UUID id, UUID orderId, Instant createdAt, Instant expiresAt) {
        this.id = id;
        this.orderId = orderId;
        this.status = STATE_ACTIVE;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public UUID id() {
        return id;
    }

    public UUID orderId() {
        return orderId;
    }

    public String status() {
        return status;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public UUID paymentId() {
        return paymentId;
    }

    public UUID lastEventId() {
        return lastEventId;
    }
}
