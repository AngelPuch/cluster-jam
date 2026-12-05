package com.clusterjam.catalog.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveLine;
import com.clusterjam.catalog.application.reservations.ReservationService;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("integration")
@SpringBootTest(properties = {
    "catalog.messaging.enabled=false",
    "catalog.outbox.enabled=false",
    "catalog.reservations.expiration-enabled=false",
    "catalog.photos.cleanup-delay-ms=3600000"
})
class ReservationStockIntegrationTest {
    private static final JsonMapper JSON = new JsonMapper();

    @Autowired
    private ReservationService reservations;

    @Autowired
    private JdbcOperations appJdbc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
    }

    @BeforeEach
    void cleanDatabase() {
        CatalogTestContainers.resetDatabase();
    }

    @Test
    void increasesOnlyReservedStockWith15MinuteExpiryAndWritesPendingOutbox() {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 24900L, 5, 0);
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(variant.variantId(), 2, 24900L)));

        reservations.reserve(command);

        JsonNode event = outboxOutcome(orderId);
        assertEquals(ReservationMessages.CREATED, event.get("type").asString());
        assertEquals(5, stockColumn(variant.variantId(), "stock_fisico"));
        assertEquals(2, stockColumn(variant.variantId(), "stock_reservado"));
        assertEquals(1, count("SELECT count(*) FROM app.reserva WHERE order_id = ? AND estado = 'ACTIVA'", orderId));
        assertEquals(1, count("SELECT count(*) FROM app.detalle_reserva dr JOIN app.reserva r "
            + "ON r.id = dr.reserva_id WHERE r.order_id = ?", orderId));
        Instant created = Instant.parse(event.get("occurredAt").asString());
        Instant expires = Instant.parse(event.get("data").get("expiresAt").asString());
        assertEquals(Duration.ofMinutes(15), Duration.between(created, expires));
        assertEquals("PENDING", appJdbc.queryForObject(
            "SELECT estado FROM app.outbox_catalogo WHERE id = ?",
            String.class, UUID.fromString(event.get("messageId").asString())));
    }

    @Test
    void rejectsWholeBasketAtomicallyWhenOneLineIsOutOfStock() {
        var available = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 0);
        var scarce = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 29900L, 1, 0);
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300), List.of(
            new ReserveLine(available.variantId(), 2, 19900L),
            new ReserveLine(scarce.variantId(), 2, 29900L)));

        reservations.reserve(command);

        JsonNode event = outboxOutcome(orderId);
        assertEquals(ReservationMessages.REJECTED, event.get("type").asString());
        assertEquals("OUT_OF_STOCK", event.get("data").get("reason").asString());
        assertEquals(0, stockColumn(available.variantId(), "stock_reservado"));
        assertEquals(0, stockColumn(scarce.variantId(), "stock_reservado"));
        assertEquals(0, count("SELECT count(*) FROM app.reserva WHERE order_id = ?", orderId));
    }

    @Test
    void rejectsBasketAtomicallyWhenExpectedPriceChanged() {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 0);
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(variant.variantId(), 1, 18900L)));

        reservations.reserve(command);

        assertEquals("PRICE_CHANGED", outboxOutcome(orderId).get("data").get("reason").asString());
        assertEquals(0, stockColumn(variant.variantId(), "stock_reservado"));
        assertEquals(0, count("SELECT count(*) FROM app.reserva WHERE order_id = ?", orderId));
    }

    @Test
    void rejectsBasketAtomicallyWhenAnyVariantIsRetired() {
        var published = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 0);
        var retired = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.RETIRED, 19900L, 5, 0);
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300), List.of(
            new ReserveLine(published.variantId(), 1, 19900L),
            new ReserveLine(retired.variantId(), 1, 19900L)));

        reservations.reserve(command);

        assertEquals("VARIANT_UNAVAILABLE", outboxOutcome(orderId).get("data").get("reason").asString());
        assertEquals(0, stockColumn(published.variantId(), "stock_reservado"));
        assertEquals(0, count("SELECT count(*) FROM app.reserva WHERE order_id = ?", orderId));
    }

    @Test
    void rejectsBasketAtomicallyWhenProductIsInDraft() {
        var draftProduct = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.DRAFT, Status.PUBLISHED, 19900L, 5, 0);
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(draftProduct.variantId(), 1, 19900L)));

        reservations.reserve(command);

        assertEquals("VARIANT_UNAVAILABLE", outboxOutcome(orderId).get("data").get("reason").asString());
        assertEquals(0, stockColumn(draftProduct.variantId(), "stock_reservado"));
    }

    @Test
    void rejectsBasketAtomicallyWhenVariantDoesNotExist() {
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(UUID.randomUUID(), 1, 19900L)));

        reservations.reserve(command);

        assertEquals("VARIANT_UNAVAILABLE", outboxOutcome(orderId).get("data").get("reason").asString());
        assertEquals(0, count("SELECT count(*) FROM app.reserva WHERE order_id = ?", orderId));
    }

    @Test
    void rejectsBasketAtomicallyWhenQuoteHasExpired() {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 0);
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().minusSeconds(1),
            List.of(new ReserveLine(variant.variantId(), 1, 19900L)));

        reservations.reserve(command);

        assertEquals("QUOTE_EXPIRED", outboxOutcome(orderId).get("data").get("reason").asString());
        assertEquals(0, stockColumn(variant.variantId(), "stock_reservado"));
    }

    @Test
    void deduplicatesRepeatedReserveCommandForApprovedOrder() {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 0);
        UUID orderId = UUID.randomUUID();
        ReserveCommand first = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(variant.variantId(), 2, 19900L)));
        reservations.reserve(first);
        JsonNode initialOutcome = outboxOutcome(orderId);

        reservations.reserve(first);
        reservations.reserve(new ReserveCommand(UUID.randomUUID(), first.type(), orderId,
            first.occurredAt(), first.data()));

        assertEquals(initialOutcome, outboxOutcome(orderId));
        assertEquals(5, stockColumn(variant.variantId(), "stock_fisico"));
        assertEquals(2, stockColumn(variant.variantId(), "stock_reservado"));
        assertEquals(1, count("SELECT count(*) FROM app.reserva WHERE order_id = ?", orderId));
        assertEquals(1, count("SELECT count(*) FROM app.inbox_catalogo WHERE order_id = ?", orderId));
    }

    @Test
    void doesNotReopenRejectedOrderEvenAfterStockIsReplenished() {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 0, 0);
        UUID rejectedOrder = UUID.randomUUID();
        ReserveCommand firstAttempt = CatalogFixtures.reserveCommand(rejectedOrder, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(variant.variantId(), 1, 19900L)));
        reservations.reserve(firstAttempt);
        JsonNode initialOutcome = outboxOutcome(rejectedOrder);
        CatalogTestContainers.adminJdbc().update(
            "UPDATE app.inventario SET stock_fisico = 5, version = version + 1 WHERE variante_id = ?",
            variant.variantId());

        reservations.reserve(firstAttempt);
        reservations.reserve(new ReserveCommand(UUID.randomUUID(), firstAttempt.type(), rejectedOrder,
            firstAttempt.occurredAt(), firstAttempt.data()));

        assertEquals("OUT_OF_STOCK", initialOutcome.get("data").get("reason").asString());
        assertEquals(initialOutcome, outboxOutcome(rejectedOrder));
        assertEquals(0, stockColumn(variant.variantId(), "stock_reservado"));
        assertEquals(0, count("SELECT count(*) FROM app.reserva WHERE order_id = ?", rejectedOrder));
        assertEquals(1, count("SELECT count(*) FROM app.inbox_catalogo WHERE order_id = ?", rejectedOrder));
    }

    @Test
    void allowsExactlyOneWinnerWhenThreeOrdersCompeteForLastUnit() throws Exception {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 29900L, 1, 0);
        List<ReserveCommand> competitors = List.of(
            CatalogFixtures.reserveCommand(UUID.randomUUID(), Instant.now().plusSeconds(300),
                List.of(new ReserveLine(variant.variantId(), 1, 29900L))),
            CatalogFixtures.reserveCommand(UUID.randomUUID(), Instant.now().plusSeconds(300),
                List.of(new ReserveLine(variant.variantId(), 1, 29900L))),
            CatalogFixtures.reserveCommand(UUID.randomUUID(), Instant.now().plusSeconds(300),
                List.of(new ReserveLine(variant.variantId(), 1, 29900L))));
        var start = new CountDownLatch(1);

        List<CompletableFuture<Void>> futures = competitors.stream()
            .map(cmd -> CompletableFuture.runAsync(() -> reserveAfter(start, cmd)))
            .toList();
        start.countDown();
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(15, TimeUnit.SECONDS);

        List<String> outcomeTypes = competitors.stream()
            .map(cmd -> outboxOutcome(cmd.orderId()).get("type").asString())
            .sorted()
            .toList();
        assertEquals(List.of(
            ReservationMessages.CREATED,
            ReservationMessages.REJECTED,
            ReservationMessages.REJECTED), outcomeTypes);
        assertEquals(1, stockColumn(variant.variantId(), "stock_fisico"));
        assertEquals(1, stockColumn(variant.variantId(), "stock_reservado"));
        assertTrue(appJdbc.queryForObject(
            "SELECT bool_and(stock_reservado >= 0 AND stock_reservado <= stock_fisico) FROM app.inventario",
            Boolean.class));
    }

    private void reserveAfter(CountDownLatch start, ReserveCommand command) {
        try {
            start.await();
            reservations.reserve(command);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private int stockColumn(UUID variantId, String column) {
        return appJdbc.queryForObject(
            "SELECT " + column + " FROM app.inventario WHERE variante_id = ?", Integer.class, variantId);
    }

    private int count(String sql, Object... args) {
        return appJdbc.queryForObject(sql, Integer.class, args);
    }

    private JsonNode outboxOutcome(UUID orderId) {
        String body = appJdbc.queryForObject("""
            SELECT o.cuerpo::text
            FROM app.inbox_catalogo i
            JOIN app.outbox_catalogo o ON o.id = i.resultado_id
            WHERE i.consumidor = ? AND i.order_id = ?
            """, String.class, ReservationMessages.RESERVE, orderId);
        return JSON.readTree(body);
    }
}
