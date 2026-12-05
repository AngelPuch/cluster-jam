package com.clusterjam.catalog.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.clusterjam.catalog.application.inventory.InventoryFailure;
import com.clusterjam.catalog.application.inventory.InventoryFailure.Reason;
import com.clusterjam.catalog.application.inventory.InventoryModels.Balance;
import com.clusterjam.catalog.application.inventory.InventoryModels.History;
import com.clusterjam.catalog.application.inventory.InventoryModels.Result;
import com.clusterjam.catalog.application.inventory.InventoryService;
import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.support.CatalogFixtures;
import com.clusterjam.catalog.support.CatalogTestContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("integration")
@SpringBootTest(properties = {
    "catalog.messaging.enabled=false",
    "catalog.outbox.enabled=false",
    "catalog.reservations.expiration-enabled=false",
    "catalog.photos.cleanup-delay-ms=3600000"
})
class InventoryPersistenceIntegrationTest {
    private static final UUID ACTOR_A = UUID.fromString("22222222-2222-4222-8222-222222222221");
    private static final UUID ACTOR_B = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @Autowired
    private InventoryService inventory;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
    }

    @BeforeEach
    void cleanDatabase() {
        CatalogTestContainers.resetDatabase();
    }

    @Test
    void increasesPhysicalStockPreservingReservedQuantity() {
        UUID variantId = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 3).variantId();

        Result added = inventory.adjust(ACTOR_A, UUID.randomUUID(), variantId, 5, "Recepción lote");
        Balance balance = inventory.balance(variantId);

        assertFalse(added.replayed());
        assertEquals(5, added.movement().physicalBefore());
        assertEquals(10, added.movement().physicalAfter());
        assertEquals(10, balance.physicalQuantity());
        assertEquals(3, balance.reservedQuantity());
        assertEquals(7, balance.availableQuantity());
        assertEquals(1, balance.version());
    }

    @Test
    void decreasesPhysicalStockDownToReservedBoundary() {
        UUID variantId = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 3).variantId();

        Result removed = inventory.adjust(ACTOR_A, UUID.randomUUID(), variantId, -2, "Merma");
        Balance balance = inventory.balance(variantId);

        assertFalse(removed.replayed());
        assertEquals(3, removed.movement().physicalAfter());
        assertEquals(3, balance.physicalQuantity());
        assertEquals(3, balance.reservedQuantity());
        assertEquals(0, balance.availableQuantity());
        assertEquals(1, balance.version());
    }

    @Test
    void rejectsWithdrawalBelowReservedStockWithoutConsumingIdempotencyKey() {
        UUID variantId = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 3).variantId();
        UUID key = UUID.randomUUID();

        InventoryFailure conflict = assertThrows(InventoryFailure.class,
            () -> inventory.adjust(ACTOR_A, key, variantId, -3, "Excede disponible"));
        Result validRetry = inventory.adjust(ACTOR_A, key, variantId, -2, "Ajuste exacto");

        assertEquals(Reason.CONFLICT, conflict.reason());
        assertFalse(validRetry.replayed());
        assertEquals(3, validRetry.movement().physicalAfter());
        assertEquals(0, inventory.balance(variantId).availableQuantity());
    }

    @Test
    void replaysIdenticalAdjustmentReturningHistoricalMovementWithoutChangingStock() {
        UUID variantId = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 0, 0).variantId();
        UUID key = UUID.randomUUID();
        Result first = inventory.adjust(ACTOR_A, key, variantId, 10, "Conteo inicial");

        Result replay = inventory.adjust(ACTOR_A, key, variantId, 10, "  Conteo inicial  ");

        assertFalse(first.replayed());
        assertTrue(replay.replayed());
        assertEquals(first.movement(), replay.movement());
        assertEquals(10, inventory.balance(variantId).physicalQuantity());
    }

    @Test
    void rejectsReusedIdempotencyKeyWithDifferentDeltaAsConflict() {
        UUID variantId = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 0, 0).variantId();
        UUID key = UUID.randomUUID();
        inventory.adjust(ACTOR_A, key, variantId, 10, "Conteo inicial");

        InventoryFailure conflict = assertThrows(InventoryFailure.class,
            () -> inventory.adjust(ACTOR_A, key, variantId, 11, "Conteo inicial"));

        assertEquals(Reason.CONFLICT, conflict.reason());
        assertEquals(10, inventory.balance(variantId).physicalQuantity());
    }

    @Test
    void rejectsReusedIdempotencyKeyWithDifferentVariantAsConflict() {
        UUID firstVariant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 0, 0).variantId();
        UUID otherVariant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 0, 0).variantId();
        UUID key = UUID.randomUUID();
        inventory.adjust(ACTOR_A, key, firstVariant, 10, "Conteo inicial");

        InventoryFailure conflict = assertThrows(InventoryFailure.class,
            () -> inventory.adjust(ACTOR_A, key, otherVariant, 10, "Conteo inicial"));

        assertEquals(Reason.CONFLICT, conflict.reason());
        assertEquals(0, inventory.balance(otherVariant).physicalQuantity());
    }

    @Test
    void isolatesIdempotencyKeyNamespaceAcrossDifferentActors() {
        UUID variantId = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 0, 0).variantId();
        UUID sharedKey = UUID.randomUUID();
        Result actorAResult = inventory.adjust(ACTOR_A, sharedKey, variantId, 10, "Conteo actor A");

        Result actorBResult = inventory.adjust(ACTOR_B, sharedKey, variantId, 1, "Conteo actor B");

        assertFalse(actorBResult.replayed());
        assertNotEquals(actorAResult.movement().id(), actorBResult.movement().id());
        assertEquals(11, inventory.balance(variantId).physicalQuantity());
    }

    @Test
    void paginatesMovementsByAscendingInventoryVersion() {
        UUID variantId = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 0, 0).variantId();
        inventory.adjust(ACTOR_A, UUID.randomUUID(), variantId, 5, "Paso 1");
        inventory.adjust(ACTOR_A, UUID.randomUUID(), variantId, 3, "Paso 2");
        inventory.adjust(ACTOR_A, UUID.randomUUID(), variantId, -2, "Paso 3");

        History firstPage = inventory.history(variantId, 0, 2);
        History secondPage = inventory.history(variantId, firstPage.nextAfterVersion(), 2);

        assertEquals(2, firstPage.items().size());
        assertEquals(1, firstPage.items().get(0).inventoryVersion());
        assertEquals(2, firstPage.items().get(1).inventoryVersion());
        assertEquals(2, firstPage.nextAfterVersion());
        assertEquals(1, secondPage.items().size());
        assertEquals(3, secondPage.items().get(0).inventoryVersion());
        assertNull(secondPage.nextAfterVersion());
    }

    @Test
    void serializesCompetingWithdrawalsForLastAvailableUnit() throws Exception {
        UUID variantId = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 3, 2).variantId();
        var barrier = new CountDownLatch(1);

        CompletableFuture<String> one = CompletableFuture.supplyAsync(() -> attemptWithdraw(barrier, variantId));
        CompletableFuture<String> two = CompletableFuture.supplyAsync(() -> attemptWithdraw(barrier, variantId));
        barrier.countDown();
        List<String> outcomes = List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS))
            .stream().sorted().toList();

        assertEquals(List.of("CONFLICT", "OK"), outcomes);
        Balance balance = inventory.balance(variantId);
        assertEquals(2, balance.physicalQuantity());
        assertEquals(2, balance.reservedQuantity());
        assertEquals(0, balance.availableQuantity());
    }

    private String attemptWithdraw(CountDownLatch barrier, UUID variantId) {
        try {
            barrier.await();
            inventory.adjust(ACTOR_A, UUID.randomUUID(), variantId, -1, "Retiro concurrente");
            return "OK";
        } catch (InventoryFailure conflict) {
            return conflict.reason().name();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
