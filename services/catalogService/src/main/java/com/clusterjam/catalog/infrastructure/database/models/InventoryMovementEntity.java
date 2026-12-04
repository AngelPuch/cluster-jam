package com.clusterjam.catalog.infrastructure.database.models;

import java.time.Instant;
import java.util.UUID;

import com.clusterjam.catalog.application.inventory.InventoryModels.Movement;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(schema = "app", name = "movimiento_inventario")
public class InventoryMovementEntity {

    public static final String TYPE_ADJUSTMENT = "AJUSTE";

    @Id
    private UUID id;

    @Column(name = "variante_id", nullable = false)
    private UUID variantId;

    @Column(name = "tipo", nullable = false, length = 16)
    private String type;

    @Column(name = "cantidad_delta", nullable = false)
    private int quantityDelta;

    @Column(name = "motivo", nullable = false, length = 200)
    private String reason;

    @Column(name = "actor_ref", nullable = false)
    private UUID actorRef;

    @Column(name = "fisico_antes", nullable = false)
    private int physicalBefore;

    @Column(name = "fisico_despues", nullable = false)
    private int physicalAfter;

    @Column(name = "reservado", nullable = false)
    private int reserved;

    @Column(name = "version_despues", nullable = false)
    private int inventoryVersion;

    @Column(name = "creado_en", insertable = false, updatable = false, nullable = false)
    private Instant createdAt;

    protected InventoryMovementEntity() {
    }

    public InventoryMovementEntity(
        UUID id, UUID variantId, int quantityDelta, String reason, UUID actorRef,
        int physicalBefore, int physicalAfter, int reserved, int inventoryVersion
    ) {
        this.id = id;
        this.variantId = variantId;
        this.type = TYPE_ADJUSTMENT;
        this.quantityDelta = quantityDelta;
        this.reason = reason;
        this.actorRef = actorRef;
        this.physicalBefore = physicalBefore;
        this.physicalAfter = physicalAfter;
        this.reserved = reserved;
        this.inventoryVersion = inventoryVersion;
    }

    public Movement toMovement() {
        return new Movement(id, variantId, type, quantityDelta, reason, actorRef,
            physicalBefore, physicalAfter, reserved, physicalAfter - reserved, inventoryVersion, createdAt);
    }
}
