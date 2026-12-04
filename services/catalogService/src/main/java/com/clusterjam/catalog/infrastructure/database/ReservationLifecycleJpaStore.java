package com.clusterjam.catalog.infrastructure.database;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.clusterjam.catalog.application.ports.ReservationLifecycleStore;
import com.clusterjam.catalog.application.reservations.InvalidReservationMessage;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.Command;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmedData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConsumeCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConsumedData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ExpiredData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReleaseCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReleasedData;
import com.clusterjam.catalog.infrastructure.database.models.CatalogInboxEntity;
import com.clusterjam.catalog.infrastructure.database.models.CatalogReservationEntity;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogInboxJpaRepository;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogInventoryJpaRepository;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogReservationDetailJpaRepository;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogReservationJpaRepository;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class ReservationLifecycleJpaStore implements ReservationLifecycleStore {

    private static final Set<String> RELEASABLE_STATES = Set.of(
        CatalogReservationEntity.STATE_ACTIVE,
        CatalogReservationEntity.STATE_CONFIRMED
    );
    private static final Set<String> CONFIRM_IDEMPOTENT_STATES = Set.of(
        CatalogReservationEntity.STATE_CONFIRMED,
        CatalogReservationEntity.STATE_RELEASED,
        CatalogReservationEntity.STATE_EXPIRED
    );
    private static final Set<String> RELEASE_IDEMPOTENT_STATES = Set.of(
        CatalogReservationEntity.STATE_RELEASED,
        CatalogReservationEntity.STATE_EXPIRED
    );

    private final CatalogInboxJpaRepository inbox;
    private final CatalogReservationJpaRepository reservations;
    private final CatalogReservationDetailJpaRepository details;
    private final CatalogInventoryJpaRepository inventories;
    private final EntityManager entities;
    private final JsonMapper json;

    public ReservationLifecycleJpaStore(
        CatalogInboxJpaRepository inbox,
        CatalogReservationJpaRepository reservations,
        CatalogReservationDetailJpaRepository details,
        CatalogInventoryJpaRepository inventories,
        EntityManager entities,
        JsonMapper json
    ) {
        this.inbox = inbox;
        this.reservations = reservations;
        this.details = details;
        this.inventories = inventories;
        this.entities = entities;
        this.json = json;
    }

    @Override
    public void transition(Command command) {
        UUID reservationId = extractReservationId(command);
        if (inbox.existsById(new CatalogInboxEntity.Key(command.type(), command.messageId()))) {
            return;
        }
        Reservation reservation = lockReservation(reservationId, command.orderId());
        validatePaymentIdentity(command, reservation);
        UUID resultId = resolveResultEventId(command, reservation);
        if (inbox.claim(command.type(), command.messageId(), command.orderId(), resultId) == 0) {
            return;
        }
        dispatchTransition(command, reservation, resultId);
    }

    @Override
    public boolean expireNext() {
        var found = reservations.findNextExpiredForUpdate();
        if (found.isEmpty()) {
            return false;
        }
        Reservation reservation = toSnapshot(found.get());
        // Detach before subsequent @Modifying updates so L1 cache stays synchronized;
        // PostgreSQL retains the FOR UPDATE SKIP LOCKED row lock until commit.
        entities.clear();
        finish(reservation, UUID.randomUUID(), CatalogReservationEntity.STATE_EXPIRED, null);
        return true;
    }

    private UUID extractReservationId(Command command) {
        return switch (command) {
            case ConfirmCommand confirm -> confirm.data().reservationId();
            case ReleaseCommand release -> release.data().reservationId();
            case ConsumeCommand consume -> consume.data().reservationId();
            default -> throw new InvalidReservationMessage();
        };
    }

    private Reservation lockReservation(UUID reservationId, UUID orderId) {
        CatalogReservationEntity found = reservations.findLockedByIdAndOrderId(reservationId, orderId)
            .orElseThrow(InvalidReservationMessage::new);
        Reservation snapshot = toSnapshot(found);
        // Detach after copying the locked state so subsequent @Modifying updates run on a clean L1 cache.
        entities.clear();
        return snapshot;
    }

    private void validatePaymentIdentity(Command command, Reservation reservation) {
        if (command instanceof ConfirmCommand confirm && reservation.paymentId() != null
            && !reservation.paymentId().equals(confirm.data().paymentId())) {
            throw new InvalidReservationMessage();
        }
    }

    private boolean willChangeState(Command command, Reservation reservation) {
        return switch (command) {
            case ConfirmCommand ignored -> CatalogReservationEntity.STATE_ACTIVE.equals(reservation.state());
            case ReleaseCommand ignored -> RELEASABLE_STATES.contains(reservation.state());
            case ConsumeCommand ignored -> CatalogReservationEntity.STATE_CONFIRMED.equals(reservation.state());
            default -> false;
        };
    }

    private UUID resolveResultEventId(Command command, Reservation reservation) {
        UUID resultId = willChangeState(command, reservation) ? UUID.randomUUID() : reservation.lastEvent();
        if (resultId == null) {
            throw new InvalidReservationMessage();
        }
        return resultId;
    }

    private void dispatchTransition(Command command, Reservation reservation, UUID resultId) {
        switch (command) {
            case ConfirmCommand confirm -> confirm(reservation, resultId, confirm);
            case ReleaseCommand release -> release(reservation, resultId, release);
            case ConsumeCommand ignored -> consume(reservation, resultId);
            default -> throw new InvalidReservationMessage();
        }
    }

    private void confirm(Reservation reservation, UUID resultId, ConfirmCommand command) {
        if (CatalogReservationEntity.STATE_ACTIVE.equals(reservation.state())) {
            Instant now = ReservationPersistenceSupport.databaseNow(entities);
            int changed = reservations.confirmActiveBeforeExpiry(
                reservation.id(), command.data().paymentId(), resultId);
            if (changed == 1) {
                ReservationPersistenceSupport.persistOutboxResult(
                    entities, json, resultId, reservation.orderId(), ReservationMessages.CONFIRMED, now,
                    new ConfirmedData(reservation.id(), command.data().paymentId()));
            } else {
                finish(reservation, resultId, CatalogReservationEntity.STATE_EXPIRED, null);
            }
        } else if (!CONFIRM_IDEMPOTENT_STATES.contains(reservation.state())) {
            throw new InvalidReservationMessage();
        }
        // A terminal no-op links inbox to the existing event; it does not invent a new fact.
    }

    private void release(Reservation reservation, UUID resultId, ReleaseCommand command) {
        if (RELEASABLE_STATES.contains(reservation.state())) {
            finish(reservation, resultId, CatalogReservationEntity.STATE_RELEASED, command.data().reason());
        } else if (!RELEASE_IDEMPOTENT_STATES.contains(reservation.state())) {
            throw new InvalidReservationMessage();
        }
    }

    private void consume(Reservation reservation, UUID resultId) {
        if (CatalogReservationEntity.STATE_CONFIRMED.equals(reservation.state())) {
            finish(reservation, resultId, CatalogReservationEntity.STATE_CONSUMED, null);
        } else if (!CatalogReservationEntity.STATE_CONSUMED.equals(reservation.state())) {
            throw new InvalidReservationMessage();
        }
    }

    private void finish(Reservation reservation, UUID eventId, String state, String reason) {
        List<Line> lines = lockReservationLines(reservation.id());
        Instant now = ReservationPersistenceSupport.databaseNow(entities);
        if (CatalogReservationEntity.STATE_EXPIRED.equals(state) && now.isBefore(reservation.expiresAt())) {
            throw new IllegalStateException("Reservation is not expired");
        }
        applyInventoryTransition(lines, state, now);
        int changed = reservations.transitionState(reservation.id(), reservation.state(), state, eventId);
        if (changed != 1) {
            throw new IllegalStateException("Reservation transition failed");
        }
        publishTerminalOutcome(reservation, eventId, state, reason, now);
    }

    private List<Line> lockReservationLines(UUID reservationId) {
        var rows = details.findByIdReservationIdOrderByIdVariantIdAsc(reservationId);
        if (rows.isEmpty()) {
            throw new IllegalStateException("Reservation has no inventory lines");
        }
        List<Line> lines = rows.stream().map(row -> new Line(row.variantId(), row.quantity())).toList();
        for (Line line : lines) {
            inventories.findLockedByVariantId(line.variantId())
                .orElseThrow(() -> new IllegalStateException("Inventory transition failed"));
        }
        // Detach locked inventory rows before JPQL @Modifying updates; row locks remain held until commit.
        entities.clear();
        return lines;
    }

    private void applyInventoryTransition(List<Line> lines, String state, Instant now) {
        boolean consume = CatalogReservationEntity.STATE_CONSUMED.equals(state);
        for (Line line : lines) {
            int changed = consume
                ? inventories.consumeStock(line.variantId(), line.quantity(), now, Integer.MAX_VALUE)
                : inventories.releaseReservedStock(line.variantId(), line.quantity(), now, Integer.MAX_VALUE);
            if (changed != 1) {
                throw new IllegalStateException("Inventory transition failed");
            }
        }
    }

    private void publishTerminalOutcome(
        Reservation reservation, UUID eventId, String state, String reason, Instant now
    ) {
        switch (state) {
            case CatalogReservationEntity.STATE_RELEASED -> ReservationPersistenceSupport.persistOutboxResult(
                entities, json, eventId, reservation.orderId(), ReservationMessages.RELEASED, now,
                new ReleasedData(reservation.id(), reason));
            case CatalogReservationEntity.STATE_EXPIRED -> ReservationPersistenceSupport.persistOutboxResult(
                entities, json, eventId, reservation.orderId(), ReservationMessages.EXPIRED, now,
                new ExpiredData(reservation.id(), reservation.expiresAt()));
            case CatalogReservationEntity.STATE_CONSUMED -> ReservationPersistenceSupport.persistOutboxResult(
                entities, json, eventId, reservation.orderId(), ReservationMessages.CONSUMED, now,
                new ConsumedData(reservation.id()));
            default -> throw new IllegalStateException("Unsupported reservation transition");
        }
    }

    private Reservation toSnapshot(CatalogReservationEntity entity) {
        return new Reservation(entity.id(), entity.orderId(), entity.status(), entity.expiresAt(),
            entity.paymentId(), entity.lastEventId());
    }

    private record Reservation(UUID id, UUID orderId, String state, Instant expiresAt,
                               UUID paymentId, UUID lastEvent) {
    }

    private record Line(UUID variantId, int quantity) {
    }
}
