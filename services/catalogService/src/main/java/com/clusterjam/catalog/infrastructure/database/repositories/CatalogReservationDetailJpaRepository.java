package com.clusterjam.catalog.infrastructure.database.repositories;

import java.util.List;
import java.util.UUID;

import com.clusterjam.catalog.infrastructure.database.models.CatalogReservationDetailEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CatalogReservationDetailJpaRepository
    extends JpaRepository<CatalogReservationDetailEntity, CatalogReservationDetailEntity.Key> {

    List<CatalogReservationDetailEntity> findByIdReservationIdOrderByIdVariantIdAsc(UUID reservationId);
}
