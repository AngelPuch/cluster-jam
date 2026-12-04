package com.clusterjam.catalog.infrastructure.database.repositories;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.clusterjam.catalog.infrastructure.database.models.InventoryMovementEntity;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InventoryMovementJpaRepository extends JpaRepository<InventoryMovementEntity, UUID> {

    List<InventoryMovementEntity> findByVariantIdAndInventoryVersionGreaterThanOrderByInventoryVersionAsc(
        UUID variantId,
        int afterVersion,
        Limit limit
    );

    Optional<InventoryMovementEntity> findByVariantIdAndId(UUID variantId, UUID id);
}
