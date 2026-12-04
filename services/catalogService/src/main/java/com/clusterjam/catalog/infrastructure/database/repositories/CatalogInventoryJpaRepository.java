package com.clusterjam.catalog.infrastructure.database.repositories;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.clusterjam.catalog.infrastructure.database.models.CatalogInventoryEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CatalogInventoryJpaRepository extends JpaRepository<CatalogInventoryEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<CatalogInventoryEntity> findLockedByVariantId(UUID variantId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update CatalogInventoryEntity i
        set i.physical = :physicalAfter, i.version = :nextVersion, i.updatedAt = :updatedAt
        where i.variantId = :variantId and i.version = :expectedVersion
        """)
    int adjustPhysicalStock(
        @Param("variantId") UUID variantId,
        @Param("physicalAfter") int physicalAfter,
        @Param("nextVersion") int nextVersion,
        @Param("expectedVersion") int expectedVersion,
        @Param("updatedAt") Instant updatedAt
    );

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update CatalogInventoryEntity i
        set i.reserved = i.reserved + :quantity, i.version = i.version + 1, i.updatedAt = :updatedAt
        where i.variantId = :variantId
            and i.physical - i.reserved >= :quantity
            and i.version < :maxVersion
        """)
    int reserveStock(
        @Param("variantId") UUID variantId,
        @Param("quantity") int quantity,
        @Param("updatedAt") Instant updatedAt,
        @Param("maxVersion") int maxVersion
    );

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update CatalogInventoryEntity i
        set i.physical = i.physical - :quantity, i.reserved = i.reserved - :quantity,
            i.version = i.version + 1, i.updatedAt = :updatedAt
        where i.variantId = :variantId
            and i.reserved >= :quantity
            and i.physical >= :quantity
            and i.version < :maxVersion
        """)
    int consumeStock(
        @Param("variantId") UUID variantId,
        @Param("quantity") int quantity,
        @Param("updatedAt") Instant updatedAt,
        @Param("maxVersion") int maxVersion
    );

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update CatalogInventoryEntity i
        set i.reserved = i.reserved - :quantity, i.version = i.version + 1, i.updatedAt = :updatedAt
        where i.variantId = :variantId
            and i.reserved >= :quantity
            and i.version < :maxVersion
        """)
    int releaseReservedStock(
        @Param("variantId") UUID variantId,
        @Param("quantity") int quantity,
        @Param("updatedAt") Instant updatedAt,
        @Param("maxVersion") int maxVersion
    );
}
