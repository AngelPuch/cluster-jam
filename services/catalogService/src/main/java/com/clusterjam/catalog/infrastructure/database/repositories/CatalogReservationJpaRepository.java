package com.clusterjam.catalog.infrastructure.database.repositories;

import java.util.Optional;
import java.util.UUID;

import com.clusterjam.catalog.infrastructure.database.models.CatalogReservationEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CatalogReservationJpaRepository extends JpaRepository<CatalogReservationEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<CatalogReservationEntity> findLockedByIdAndOrderId(UUID id, UUID orderId);

    // Native PostgreSQL SQL is retained here because expiration polling requires PostgreSQL wall-clock
    // clock_timestamp() combined with LIMIT 1 FOR UPDATE SKIP LOCKED to avoid contention between workers.
    @Query(value = """
        SELECT id, order_id, estado, creado_en, expira_en, payment_id, ultimo_evento_id
        FROM app.reserva
        WHERE estado = 'ACTIVA' AND expira_en <= clock_timestamp()
        ORDER BY expira_en, id
        LIMIT 1 FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    Optional<CatalogReservationEntity> findNextExpiredForUpdate();

    // Native PostgreSQL SQL is retained here so expiration is evaluated against PostgreSQL wall-clock
    // clock_timestamp() right inside the conditional UPDATE after waiting for the reservation row lock
    // (CURRENT_TIMESTAMP stays frozen at transaction start).
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
        UPDATE app.reserva
        SET estado = 'CONFIRMADA', payment_id = :paymentId, ultimo_evento_id = :resultId
        WHERE id = :id AND estado = 'ACTIVA' AND expira_en > clock_timestamp()
        """, nativeQuery = true)
    int confirmActiveBeforeExpiry(
        @Param("id") UUID id,
        @Param("paymentId") UUID paymentId,
        @Param("resultId") UUID resultId
    );

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update CatalogReservationEntity r
        set r.status = :nextStatus, r.lastEventId = :eventId
        where r.id = :id and r.status = :expectedStatus
        """)
    int transitionState(
        @Param("id") UUID id,
        @Param("expectedStatus") String expectedStatus,
        @Param("nextStatus") String nextStatus,
        @Param("eventId") UUID eventId
    );
}
