package com.clusterjam.catalog.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.reservations.InvalidReservationMessage;
import com.clusterjam.catalog.application.reservations.ReservationLifecycleService;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConsumeCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConsumeData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReleaseCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReleaseData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveLine;
import com.clusterjam.catalog.application.reservations.ReservationService;
import com.clusterjam.catalog.interfaces.workers.ReservationExpirationWorker;
import com.clusterjam.catalog.support.CatalogFixtures;
import com.clusterjam.catalog.support.CatalogTestContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("integration")
@SpringBootTest(properties = {
    "catalog.messaging.enabled=false",
    "catalog.outbox.enabled=false",
    "catalog.reservations.expiration-enabled=false",
    "catalog.photos.cleanup-delay-ms=3600000"
})
class ReservationLifecycleIntegrationTest {
    @Autowired
    private ReservationService reservations;

    @Autowired
    private ReservationLifecycleService lifecycle;

    @Autowired
    private JdbcOperations appJdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
    }

    @BeforeEach
    void cleanDatabase() {
        CatalogTestContainers.resetDatabase();
    }

    @Test
    void confirmsActiveReservationPreservingPhysicalAndReservedStockIdempotently() {
        Purchase purchase = createActivePurchase(5, 2);
        var confirm = confirm(purchase);
        int initialVersion = stock(purchase.variantId(), "version");

        lifecycle.transition(confirm);
        lifecycle.transition(confirm);
        lifecycle.transition(confirm(purchase));

        assertEquals("CONFIRMADA", reservationState(purchase.reservationId()));
        assertEquals(5, stock(purchase.variantId(), "stock_fisico"));
        assertEquals(2, stock(purchase.variantId(), "stock_reservado"));
        assertEquals(initialVersion, stock(purchase.variantId(), "version"));
        assertEquals(1, outboxCount(purchase.orderId(), ReservationMessages.CONFIRMED));
    }

    @Test
    void consumesConfirmedReservationRemovingPhysicalAndReservedStockOnce() {
        Purchase purchase = createActivePurchase(5, 2);
        lifecycle.transition(confirm(purchase));
        int versionBeforeConsume = stock(purchase.variantId(), "version");
        var consume = consume(purchase);

        lifecycle.transition(consume);
        lifecycle.transition(consume);
        lifecycle.transition(consume(purchase));

        assertEquals("CONSUMIDA", reservationState(purchase.reservationId()));
        assertEquals(3, stock(purchase.variantId(), "stock_fisico"));
        assertEquals(0, stock(purchase.variantId(), "stock_reservado"));
        assertEquals(versionBeforeConsume + 1, stock(purchase.variantId(), "version"));
        assertEquals(1, outboxCount(purchase.orderId(), ReservationMessages.CONSUMED));
    }

    @Test
    void releasesActiveReservationRemovingOnlyReservedStockOnce() {
        Purchase purchase = createActivePurchase(5, 2);
        var release = release(purchase);

        lifecycle.transition(release);
        lifecycle.transition(release);
        lifecycle.transition(release(purchase));

        assertEquals("LIBERADA", reservationState(purchase.reservationId()));
        assertEquals(5, stock(purchase.variantId(), "stock_fisico"));
        assertEquals(0, stock(purchase.variantId(), "stock_reservado"));
        assertEquals(1, outboxCount(purchase.orderId(), ReservationMessages.RELEASED));
    }

    @Test
    void releasesConfirmedReservationRemovingOnlyReservedStockOnce() {
        Purchase purchase = createActivePurchase(5, 2);
        lifecycle.transition(confirm(purchase));
        var release = release(purchase);

        lifecycle.transition(release);
        lifecycle.transition(release);
        lifecycle.transition(release(purchase));

        assertEquals("LIBERADA", reservationState(purchase.reservationId()));
        assertEquals(5, stock(purchase.variantId(), "stock_fisico"));
        assertEquals(0, stock(purchase.variantId(), "stock_reservado"));
        assertEquals(1, outboxCount(purchase.orderId(), ReservationMessages.RELEASED));
    }

    @Test
    void keepsReleasedTerminalEvidenceWhenLateConfirmArrives() {
        Purchase purchase = createActivePurchase(5, 2);
        lifecycle.transition(release(purchase));

        lifecycle.transition(confirm(purchase));

        assertEquals("LIBERADA", reservationState(purchase.reservationId()));
        assertEquals(0, stock(purchase.variantId(), "stock_reservado"));
        assertEquals(0, outboxCount(purchase.orderId(), ReservationMessages.CONFIRMED));
        assertEquals(1, outboxCount(purchase.orderId(), ReservationMessages.RELEASED));
    }

    @Test
    void rejectsConfirmForForeignOrderIdWithoutMutatingState() {
        Purchase active = createActivePurchase(5, 2);
        var foreignConfirm = new ConfirmCommand(UUID.randomUUID(), ReservationMessages.CONFIRM, UUID.randomUUID(),
            Instant.now(), new ConfirmData(active.reservationId(), active.paymentId()));

        assertThrows(InvalidReservationMessage.class, () -> lifecycle.transition(foreignConfirm));

        assertEquals("ACTIVA", reservationState(active.reservationId()));
        assertEquals(2, stock(active.variantId(), "stock_reservado"));
        assertEquals(0, nonReserveInboxCount(active.orderId()));
    }

    @Test
    void rejectsConsumeBeforeConfirmationWithoutMutatingState() {
        Purchase active = createActivePurchase(5, 2);

        assertThrows(InvalidReservationMessage.class, () -> lifecycle.transition(consume(active)));

        assertEquals("ACTIVA", reservationState(active.reservationId()));
        assertEquals(5, stock(active.variantId(), "stock_fisico"));
        assertEquals(2, stock(active.variantId(), "stock_reservado"));
        assertEquals(0, nonReserveInboxCount(active.orderId()));
    }

    @Test
    void rejectsConfirmWithConflictingPaymentIdWithoutCreatingNewEvent() {
        Purchase purchase = createActivePurchase(5, 2);
        lifecycle.transition(confirm(purchase));
        var conflictingPayment = new ConfirmCommand(UUID.randomUUID(), ReservationMessages.CONFIRM, purchase.orderId(),
            Instant.now(), new ConfirmData(purchase.reservationId(), UUID.randomUUID()));

        assertThrows(InvalidReservationMessage.class, () -> lifecycle.transition(conflictingPayment));

        assertEquals("CONFIRMADA", reservationState(purchase.reservationId()));
        assertEquals(1, outboxCount(purchase.orderId(), ReservationMessages.CONFIRMED));
    }

    @Test
    void rejectsReleaseOnAlreadyConsumedReservationWithoutMutatingState() {
        Purchase purchase = createActivePurchase(5, 2);
        lifecycle.transition(confirm(purchase));
        lifecycle.transition(consume(purchase));

        assertThrows(InvalidReservationMessage.class, () -> lifecycle.transition(release(purchase)));

        assertEquals("CONSUMIDA", reservationState(purchase.reservationId()));
        assertEquals(3, stock(purchase.variantId(), "stock_fisico"));
        assertEquals(0, stock(purchase.variantId(), "stock_reservado"));
        assertEquals(0, outboxCount(purchase.orderId(), ReservationMessages.RELEASED));
    }

    @Test
    void expiresActiveReservationUsingDatabaseWallClockAfterRowLockWait() throws Exception {
        Purchase purchase = createActivePurchase(5, 2);
        var started = new CountDownLatch(1);
        CompletableFuture<Void> pendingConfirm;

        try (var holder = CatalogTestContainers.adminDataSource().getConnection()) {
            holder.setAutoCommit(false);
            try (var stmt = holder.prepareStatement("SELECT id FROM app.reserva WHERE id = ? FOR UPDATE")) {
                stmt.setObject(1, purchase.reservationId());
                stmt.executeQuery().close();
            }
            pendingConfirm = CompletableFuture.runAsync(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {
                    appJdbc.execute("SET LOCAL lock_timeout = '4s'");
                    appJdbc.execute("SET LOCAL statement_timeout = '5s'");
                    appJdbc.queryForObject("SELECT current_timestamp", Timestamp.class);
                    started.countDown();
                    lifecycle.transition(confirm(purchase));
                }));
            assertTrue(started.await(3, TimeUnit.SECONDS));
            try (var update = holder.prepareStatement("""
                UPDATE app.reserva
                SET creado_en = clock_timestamp() - interval '20 minutes',
                    expira_en = clock_timestamp() + interval '400 milliseconds'
                WHERE id = ?
                """)) {
                update.setObject(1, purchase.reservationId());
                update.executeUpdate();
            }
            Thread.sleep(650);
            assertFalse(pendingConfirm.isDone());
            holder.commit();
        }
        pendingConfirm.get(10, TimeUnit.SECONDS);

        assertEquals("EXPIRADA", reservationState(purchase.reservationId()));
        assertEquals(5, stock(purchase.variantId(), "stock_fisico"));
        assertEquals(0, stock(purchase.variantId(), "stock_reservado"));
        assertEquals(1, outboxCount(purchase.orderId(), ReservationMessages.EXPIRED));
        assertEquals(0, outboxCount(purchase.orderId(), ReservationMessages.CONFIRMED));
    }

    @Test
    void expirationWorkerExpiresDueActiveReservationAndKeepsEvidenceOnLateRelease() {
        Purchase abandoned = createActivePurchase(5, 2);
        setExpiry(abandoned.reservationId(), Instant.now().minusSeconds(60));
        var worker = new ReservationExpirationWorker(lifecycle);

        worker.expire();
        worker.expire();
        lifecycle.transition(release(abandoned));

        assertEquals("EXPIRADA", reservationState(abandoned.reservationId()));
        assertEquals(0, stock(abandoned.variantId(), "stock_reservado"));
        assertEquals(5, stock(abandoned.variantId(), "stock_fisico"));
        assertEquals(1, outboxCount(abandoned.orderId(), ReservationMessages.EXPIRED));
        assertEquals(0, outboxCount(abandoned.orderId(), ReservationMessages.RELEASED));
    }

    @Test
    void expirationWorkerIgnoresConfirmedReservationPastExpiryTimestamp() {
        Purchase confirmed = createActivePurchase(5, 2);
        lifecycle.transition(confirm(confirmed));
        setExpiry(confirmed.reservationId(), Instant.now().minusSeconds(60));
        var worker = new ReservationExpirationWorker(lifecycle);

        worker.expire();

        assertEquals("CONFIRMADA", reservationState(confirmed.reservationId()));
        assertEquals(2, stock(confirmed.variantId(), "stock_reservado"));
        assertEquals(0, outboxCount(confirmed.orderId(), ReservationMessages.EXPIRED));
    }

    private void setExpiry(UUID reservationId, Instant expiresAt) {
        CatalogTestContainers.adminJdbc().update("""
            UPDATE app.reserva SET creado_en = ?, expira_en = ? WHERE id = ?
            """, Timestamp.from(expiresAt.minusSeconds(900)), Timestamp.from(expiresAt), reservationId);
    }

    private Purchase createActivePurchase(int physical, int qty) {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, physical, 0);
        UUID orderId = UUID.randomUUID();
        reservations.reserve(CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(variant.variantId(), qty, 19900L))));
        UUID reservationId = appJdbc.queryForObject(
            "SELECT id FROM app.reserva WHERE order_id = ?", UUID.class, orderId);
        return new Purchase(orderId, reservationId, variant.variantId(), UUID.randomUUID());
    }

    private ConfirmCommand confirm(Purchase purchase) {
        return new ConfirmCommand(UUID.randomUUID(), ReservationMessages.CONFIRM, purchase.orderId(),
            Instant.now(), new ConfirmData(purchase.reservationId(), purchase.paymentId()));
    }

    private ReleaseCommand release(Purchase purchase) {
        return new ReleaseCommand(UUID.randomUUID(), ReservationMessages.RELEASE, purchase.orderId(),
            Instant.now(), new ReleaseData(purchase.reservationId(), "Cancelación de prueba"));
    }

    private ConsumeCommand consume(Purchase purchase) {
        return new ConsumeCommand(UUID.randomUUID(), ReservationMessages.CONSUME, purchase.orderId(),
            Instant.now(), new ConsumeData(purchase.reservationId()));
    }

    private String reservationState(UUID reservationId) {
        return appJdbc.queryForObject("SELECT estado FROM app.reserva WHERE id = ?", String.class, reservationId);
    }

    private int stock(UUID variantId, String column) {
        return appJdbc.queryForObject(
            "SELECT " + column + " FROM app.inventario WHERE variante_id = ?", Integer.class, variantId);
    }

    private int outboxCount(UUID orderId, String type) {
        return appJdbc.queryForObject(
            "SELECT count(*) FROM app.outbox_catalogo WHERE cuerpo->>'orderId' = ? AND routing_key = ?",
            Integer.class, orderId.toString(), type);
    }

    private int nonReserveInboxCount(UUID orderId) {
        return appJdbc.queryForObject(
            "SELECT count(*) FROM app.inbox_catalogo WHERE order_id = ? AND consumidor <> ?",
            Integer.class, orderId, ReservationMessages.RESERVE);
    }

    private record Purchase(UUID orderId, UUID reservationId, UUID variantId, UUID paymentId) {
    }
}
