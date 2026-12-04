package com.clusterjam.catalog.infrastructure.database;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.clusterjam.catalog.application.ports.ReservationStore;
import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.products.CatalogProducts.Variant;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.CreatedData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.RejectedData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveLine;
import com.clusterjam.catalog.infrastructure.database.models.CatalogReservationDetailEntity;
import com.clusterjam.catalog.infrastructure.database.models.CatalogReservationEntity;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogInboxJpaRepository;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogInventoryJpaRepository;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogProductJpaRepository;
import com.clusterjam.catalog.infrastructure.database.repositories.CatalogVariantJpaRepository;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class ReservationJpaStore implements ReservationStore {

    private static final String REASON_QUOTE_EXPIRED = "QUOTE_EXPIRED";
    private static final String REASON_VARIANT_UNAVAILABLE = "VARIANT_UNAVAILABLE";
    private static final String REASON_PRICE_CHANGED = "PRICE_CHANGED";
    private static final String REASON_OUT_OF_STOCK = "OUT_OF_STOCK";

    private final CatalogInboxJpaRepository inbox;
    private final CatalogProductJpaRepository products;
    private final CatalogVariantJpaRepository variants;
    private final CatalogInventoryJpaRepository inventories;
    private final EntityManager entities;
    private final JsonMapper json;

    public ReservationJpaStore(
        CatalogInboxJpaRepository inbox,
        CatalogProductJpaRepository products,
        CatalogVariantJpaRepository variants,
        CatalogInventoryJpaRepository inventories,
        EntityManager entities,
        JsonMapper json
    ) {
        this.inbox = inbox;
        this.products = products;
        this.variants = variants;
        this.inventories = inventories;
        this.entities = entities;
        this.json = json;
    }

    @Override
    public void reserve(ReserveCommand command) {
        UUID resultId = UUID.randomUUID();
        int claimed = inbox.claim(ReservationMessages.RESERVE, command.messageId(), command.orderId(), resultId);
        if (claimed == 0) {
            return;
        }

        List<ReserveLine> lines = command.data().lines().stream()
            .sorted(Comparator.comparing(line -> line.variantId().toString()))
            .toList();
        List<Stock> stocks = lockStocks(lines);
        Instant now = ReservationPersistenceSupport.databaseNow(entities);
        String reason = rejection(command, lines, stocks, now);
        if (reason != null) {
            ReservationPersistenceSupport.persistOutboxResult(
                entities, json, resultId, command.orderId(), ReservationMessages.REJECTED, now,
                new RejectedData(reason));
            return;
        }

        UUID reservationId = UUID.randomUUID();
        Instant expiresAt = now.plusSeconds(ReservationMessages.RESERVATION_TTL_SECONDS);
        entities.persist(new CatalogReservationEntity(reservationId, command.orderId(), now, expiresAt));
        entities.flush();
        for (ReserveLine line : lines) {
            int changed = inventories.reserveStock(line.variantId(), line.quantity(), now, Integer.MAX_VALUE);
            if (changed != 1) {
                throw new IllegalStateException("Inventory update failed");
            }
            entities.persist(new CatalogReservationDetailEntity(
                reservationId, line.variantId(), line.quantity(), line.expectedBasePriceCents()));
        }
        ReservationPersistenceSupport.persistOutboxResult(
            entities, json, resultId, command.orderId(), ReservationMessages.CREATED, now,
            new CreatedData(reservationId, expiresAt));
    }

    private List<Stock> lockStocks(List<ReserveLine> lines) {
        List<UUID> variantIds = lines.stream().map(ReserveLine::variantId).toList();
        List<UUID> productIds = variantIds.isEmpty() ? List.of() : variants.findDistinctProductIdsByIds(variantIds);

        // producto_id cannot be changed by the API/application role; lock in deterministic UUID order.
        Map<UUID, Status> productStatuses = new HashMap<>();
        for (UUID productId : productIds.stream().sorted(Comparator.comparing(UUID::toString)).toList()) {
            products.findSharedLockedById(productId)
                .ifPresent(product -> productStatuses.put(productId, product.toProduct().status()));
        }
        Map<UUID, Variant> lockedVariants = new HashMap<>();
        for (ReserveLine line : lines) {
            variants.findSharedLockedById(line.variantId())
                .ifPresent(variant -> lockedVariants.put(line.variantId(), variant.toVariant()));
        }

        var stocks = new ArrayList<Stock>();
        for (ReserveLine line : lines) {
            Variant variant = lockedVariants.get(line.variantId());
            if (variant == null) {
                continue;
            }
            Status productStatus = productStatuses.get(variant.productId());
            if (productStatus == null) {
                continue;
            }
            inventories.findLockedByVariantId(line.variantId())
                .ifPresent(inventory -> stocks.add(new Stock(
                    inventory.physical(), inventory.reserved(), variant.basePriceCents(),
                    variant.status(), productStatus)));
        }
        // Detach locked entities before @Modifying JPQL updates so L1 cache stays clean;
        // PostgreSQL retains FOR SHARE / FOR UPDATE row locks until transaction commit.
        entities.clear();
        return stocks;
    }

    private String rejection(ReserveCommand command, List<ReserveLine> lines, List<Stock> stocks, Instant now) {
        if (!now.isBefore(command.data().quoteValidUntil())) {
            return REASON_QUOTE_EXPIRED;
        }
        if (stocks.size() != lines.size() || stocks.stream().anyMatch(stock ->
            stock.variantState() != Status.PUBLISHED || stock.productState() != Status.PUBLISHED)) {
            return REASON_VARIANT_UNAVAILABLE;
        }
        for (int index = 0; index < lines.size(); index++) {
            if (stocks.get(index).price() != lines.get(index).expectedBasePriceCents()) {
                return REASON_PRICE_CHANGED;
            }
        }
        for (int index = 0; index < lines.size(); index++) {
            Stock stock = stocks.get(index);
            if (stock.physical() - stock.reserved() < lines.get(index).quantity()) {
                return REASON_OUT_OF_STOCK;
            }
        }
        return null;
    }

    private record Stock(int physical, int reserved, long price, Status variantState, Status productState) {
    }
}
