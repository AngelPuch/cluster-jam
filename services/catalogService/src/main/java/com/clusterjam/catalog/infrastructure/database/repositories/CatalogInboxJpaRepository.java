package com.clusterjam.catalog.infrastructure.database.repositories;

import java.util.UUID;

import com.clusterjam.catalog.infrastructure.database.models.CatalogInboxEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CatalogInboxJpaRepository
    extends JpaRepository<CatalogInboxEntity, CatalogInboxEntity.Key> {

    // Native PostgreSQL SQL is retained here because INSERT ... ON CONFLICT DO NOTHING deduplicates
    // across both the primary key (consumidor, message_id) and the unique constraint (consumidor, order_id)
    // atomically without aborting the active transaction.
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
        INSERT INTO app.inbox_catalogo(consumidor, message_id, order_id, resultado_id)
        VALUES (:consumer, :messageId, :orderId, :resultId)
        ON CONFLICT DO NOTHING
        """, nativeQuery = true)
    int claim(
        @Param("consumer") String consumer,
        @Param("messageId") UUID messageId,
        @Param("orderId") UUID orderId,
        @Param("resultId") UUID resultId
    );
}
