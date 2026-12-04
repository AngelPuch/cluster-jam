package com.clusterjam.catalog.infrastructure.database.repositories;

import java.util.UUID;

import com.clusterjam.catalog.infrastructure.database.models.InventoryIdempotencyEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InventoryIdempotencyJpaRepository
    extends JpaRepository<InventoryIdempotencyEntity, InventoryIdempotencyEntity.Key> {

    // Native PostgreSQL SQL is retained here because INSERT ... ON CONFLICT DO NOTHING serializes
    // competing idempotency claims atomically without aborting the active transaction (unlike JPA
    // persist catching SQLState 23505, which marks the PostgreSQL transaction as aborted).
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
        INSERT INTO app.idempotencia_ajuste(actor_ref, operacion, clave, solicitud_hash, movimiento_id)
        VALUES (:actor, :operation, :key, :hash, :movementId)
        ON CONFLICT (actor_ref, operacion, clave) DO NOTHING
        """, nativeQuery = true)
    int claimAdjustment(
        @Param("actor") UUID actor,
        @Param("operation") String operation,
        @Param("key") UUID key,
        @Param("hash") String hash,
        @Param("movementId") UUID movementId
    );
}
