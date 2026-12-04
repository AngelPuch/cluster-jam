package com.clusterjam.catalog.infrastructure.database.models;

import java.time.Instant;
import java.util.UUID;

import com.clusterjam.catalog.application.inventory.InventoryModels.Balance;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(schema = "app", name = "inventario")
public class CatalogInventoryEntity {

    @Id
    @Column(name = "variante_id")
    private UUID variantId;

    @Column(name = "stock_fisico", insertable = false, nullable = false)
    private int physical;

    @Column(name = "stock_reservado", insertable = false, nullable = false)
    private int reserved;

    @Column(name = "version", insertable = false, nullable = false)
    private int version;

    @Column(name = "actualizado_en", insertable = false, nullable = false)
    private Instant updatedAt;

    protected CatalogInventoryEntity() {
    }

    public CatalogInventoryEntity(UUID variantId) {
        this.variantId = variantId;
    }

    public UUID variantId() {
        return variantId;
    }

    public int physical() {
        return physical;
    }

    public int reserved() {
        return reserved;
    }

    public int version() {
        return version;
    }

    public Balance toBalance() {
        return new Balance(variantId, physical, reserved, physical - reserved, version);
    }
}
