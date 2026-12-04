package com.clusterjam.catalog.infrastructure.database.repositories;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.clusterjam.catalog.infrastructure.database.models.CatalogVariantEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CatalogVariantJpaRepository extends JpaRepository<CatalogVariantEntity, UUID> {

    boolean existsByProductIdAndColorId(UUID productId, short colorId);

    List<CatalogVariantEntity> findByProductIdOrderByIdAsc(UUID productId, Limit limit);

    List<CatalogVariantEntity> findByProductIdAndIdGreaterThanOrderByIdAsc(UUID productId, UUID after, Limit limit);

    Optional<CatalogVariantEntity> findByProductIdAndId(UUID productId, UUID id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<CatalogVariantEntity> findSharedLockedById(UUID id);

    @Query("select distinct v.productId from CatalogVariantEntity v where v.id in :ids")
    List<UUID> findDistinctProductIdsByIds(@Param("ids") Collection<UUID> ids);
}
