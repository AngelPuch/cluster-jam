package com.clusterjam.catalog.infrastructure.database;

import java.time.Instant;
import java.util.UUID;

import com.clusterjam.catalog.application.inventory.InventoryFailure;
import com.clusterjam.catalog.application.inventory.InventoryModels.Adjustment;
import com.clusterjam.catalog.application.inventory.InventoryModels.Balance;
import com.clusterjam.catalog.application.inventory.InventoryModels.History;
import com.clusterjam.catalog.application.inventory.InventoryModels.Movement;
import com.clusterjam.catalog.application.inventory.InventoryModels.Result;
import com.clusterjam.catalog.application.ports.InventoryStore;
import com.clusterjam.catalog.infrastructure.database.models.CatalogInventoryEntity;
import com.clusterjam.catalog.infrastructure.database.models.InventoryIdempotencyEntity;
import com.clusterjam.catalog.infrastructure.database.models.InventoryMovementEntity;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogInventoryJpaRepository;
import com.clusterjam.catalog.infrastructure.database.repositories.InventoryIdempotencyJpaRepository;
import com.clusterjam.catalog.infrastructure.database.repositories.InventoryMovementJpaRepository;
import jakarta.persistence.EntityManager;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;

@Repository
public class InventoryJpaStore implements InventoryStore {

    private static final String OPERATION_ADJUST_INVENTORY = "ADJUST_INVENTORY_V1";

    private final CatalogInventoryJpaRepository inventories;
    private final InventoryMovementJpaRepository movements;
    private final InventoryIdempotencyJpaRepository idempotencies;
    private final EntityManager entities;

    public InventoryJpaStore(
        CatalogInventoryJpaRepository inventories,
        InventoryMovementJpaRepository movements,
        InventoryIdempotencyJpaRepository idempotencies,
        EntityManager entities
    ) {
        this.inventories = inventories;
        this.movements = movements;
        this.idempotencies = idempotencies;
        this.entities = entities;
    }

    @Override
    public Balance balance(UUID variantId) {
        return inventories.findById(variantId)
            .map(CatalogInventoryEntity::toBalance)
            .orElseThrow(() -> new InventoryFailure(InventoryFailure.Reason.MISSING));
    }

    @Override
    public Result adjust(UUID actor, UUID key, String hash, Adjustment input) {
        UUID movementId = UUID.randomUUID();
        int inserted = idempotencies.claimAdjustment(actor, OPERATION_ADJUST_INVENTORY, key, hash, movementId);
        if (inserted == 0) {
            return replayExisting(actor, key, hash, input.variantId());
        }

        Balance before = inventories.findLockedByVariantId(input.variantId())
            .map(CatalogInventoryEntity::toBalance)
            .orElseThrow(() -> new InventoryFailure(InventoryFailure.Reason.MISSING));
        long after = (long) before.physicalQuantity() + input.quantityDelta();
        if (after < before.reservedQuantity() || after > Integer.MAX_VALUE
            || before.version() == Integer.MAX_VALUE) {
            throw new InventoryFailure(InventoryFailure.Reason.CONFLICT);
        }
        int nextVersion = before.version() + 1;
        int updated = inventories.adjustPhysicalStock(
            input.variantId(), (int) after, nextVersion, before.version(), Instant.now());
        if (updated != 1) {
            throw new InventoryFailure(InventoryFailure.Reason.CONFLICT);
        }

        var movement = new InventoryMovementEntity(movementId, input.variantId(), input.quantityDelta(),
            input.reason(), actor, before.physicalQuantity(), (int) after, before.reservedQuantity(), nextVersion);
        entities.persist(movement);
        entities.flush();
        entities.detach(movement);
        return new Result(movement(input.variantId(), movementId), false);
    }

    @Override
    public History history(UUID variantId, int afterVersion, int limit) {
        balance(variantId);
        var rows = movements
            .findByVariantIdAndInventoryVersionGreaterThanOrderByInventoryVersionAsc(
                variantId, afterVersion, Limit.of(limit + 1))
            .stream()
            .map(InventoryMovementEntity::toMovement)
            .toList();
        boolean more = rows.size() > limit;
        var items = rows.stream().limit(limit).toList();
        Integer next = more ? items.getLast().inventoryVersion() : null;
        return new History(items, next);
    }

    @Override
    public Movement movement(UUID variantId, UUID movementId) {
        return movements.findByVariantIdAndId(variantId, movementId)
            .map(InventoryMovementEntity::toMovement)
            .orElseThrow(() -> new InventoryFailure(InventoryFailure.Reason.MISSING));
    }

    private Result replayExisting(UUID actor, UUID key, String hash, UUID variantId) {
        var stored = idempotencies.findById(new InventoryIdempotencyEntity.Key(actor, OPERATION_ADJUST_INVENTORY, key))
            .orElseThrow(() -> new InventoryFailure(InventoryFailure.Reason.CONFLICT));
        if (!hash.equals(stored.requestHash())) {
            throw new InventoryFailure(InventoryFailure.Reason.CONFLICT);
        }
        return new Result(movement(variantId, stored.movementId()), true);
    }
}
