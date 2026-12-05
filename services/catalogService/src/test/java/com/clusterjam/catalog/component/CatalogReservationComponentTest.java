package com.clusterjam.catalog.component;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.clusterjam.catalog.application.products.CatalogProducts.Status;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConsumeCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConsumeData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReleaseCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReleaseData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveLine;
import com.clusterjam.catalog.interfaces.workers.ReservationExpirationWorker;
import com.clusterjam.catalog.support.CatalogFixtures;
import com.clusterjam.catalog.support.CatalogFixtures.DeliveredAmqpMessage;
import com.clusterjam.catalog.support.CatalogTestContainers;
import com.rabbitmq.client.ConnectionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Tag("component")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "catalog.messaging.enabled=true",
        "catalog.outbox.enabled=true",
        "catalog.reservations.expiration-enabled=true",
        "catalog.photos.cleanup-delay-ms=3600000"
    }
)
class CatalogReservationComponentTest {
    @Autowired
    private JdbcOperations appJdbc;

    @Autowired
    private ReservationExpirationWorker expirationWorker;

    private ConnectionFactory rabbitFactory;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
        CatalogTestContainers.registerRabbit(registry);
    }

    @BeforeEach
    void resetEnvironment() {
        CatalogTestContainers.resetDatabase();
        CatalogTestContainers.purgeRabbitQueues();
        rabbitFactory = CatalogTestContainers.adminRabbitConnectionFactory();
    }

    @Test
    void processesReserveCommandAndPublishesReservationCreatedEvent() {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 24900L, 6, 0);
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(variant.variantId(), 2, 24900L)));

        CatalogFixtures.publishCommand(rabbitFactory, command);
        DeliveredAmqpMessage createdEvent = awaitSingleOrderEvent(ReservationMessages.CREATED);

        assertEquals(ReservationMessages.EVENTS_EXCHANGE, createdEvent.exchange());
        assertEquals(ReservationMessages.CREATED, createdEvent.routingKey());
        assertEquals(orderId.toString(), createdEvent.correlationId());
        assertEquals(2, createdEvent.deliveryMode());
        Instant occurred = Instant.parse(createdEvent.body().get("occurredAt").asString());
        Instant expires = Instant.parse(createdEvent.body().get("data").get("expiresAt").asString());
        assertEquals(Duration.ofMinutes(15), Duration.between(occurred, expires));
        assertEquals(6, stockColumn(variant.variantId(), "stock_fisico"));
        assertEquals(2, stockColumn(variant.variantId(), "stock_reservado"));
        assertEquals("ACTIVA", reservationState(orderId));
        assertEquals("PUBLISHED", appJdbc.queryForObject(
            "SELECT estado FROM app.outbox_catalogo WHERE id = ?",
            String.class, UUID.fromString(createdEvent.messageId())));
    }

    @Test
    void rejectsAtomicBasketOverBrokerAndPublishesReservationRejectedEvent() {
        var available = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, 5, 0);
        var scarce = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 29900L, 1, 0);
        UUID orderId = UUID.randomUUID();
        var command = CatalogFixtures.reserveCommand(orderId, Instant.now().plusSeconds(300), List.of(
            new ReserveLine(available.variantId(), 2, 19900L),
            new ReserveLine(scarce.variantId(), 2, 29900L)));

        CatalogFixtures.publishCommand(rabbitFactory, command);
        DeliveredAmqpMessage rejectedEvent = awaitSingleOrderEvent(ReservationMessages.REJECTED);

        assertEquals("OUT_OF_STOCK", rejectedEvent.body().get("data").get("reason").asString());
        assertEquals(0, stockColumn(available.variantId(), "stock_reservado"));
        assertEquals(0, stockColumn(scarce.variantId(), "stock_reservado"));
        assertEquals(0, appJdbc.queryForObject(
            "SELECT count(*) FROM app.reserva WHERE order_id = ?", Integer.class, orderId));
    }

    @Test
    void confirmsActiveReservationOverBrokerDeduplicatingRepeatedDelivery() {
        ActiveReservation active = reserveViaBroker(5, 2);
        UUID paymentId = UUID.randomUUID();
        var confirm = new ConfirmCommand(UUID.randomUUID(), ReservationMessages.CONFIRM, active.orderId(),
            Instant.now(), new ConfirmData(active.reservationId(), paymentId));

        CatalogFixtures.publishCommand(rabbitFactory, confirm);
        CatalogFixtures.publishCommand(rabbitFactory, confirm);
        DeliveredAmqpMessage confirmed = awaitSingleOrderEvent(ReservationMessages.CONFIRMED);

        assertEquals(active.reservationId().toString(), confirmed.body().get("data").get("reservationId").asString());
        assertEquals(paymentId.toString(), confirmed.body().get("data").get("paymentId").asString());
        assertEquals("CONFIRMADA", reservationState(active.orderId()));
        assertEquals(5, stockColumn(active.variantId(), "stock_fisico"));
        assertEquals(2, stockColumn(active.variantId(), "stock_reservado"));
        assertTrue(CatalogFixtures.drainQueue(rabbitFactory, CatalogTestContainers.ORDERS_QUEUE).isEmpty());
    }

    @Test
    void consumesConfirmedReservationOverBrokerDeduplicatingRepeatedDelivery() {
        ActiveReservation active = reserveViaBroker(5, 2);
        CatalogFixtures.publishCommand(rabbitFactory, new ConfirmCommand(
            UUID.randomUUID(), ReservationMessages.CONFIRM, active.orderId(),
            Instant.now(), new ConfirmData(active.reservationId(), UUID.randomUUID())));
        awaitSingleOrderEvent(ReservationMessages.CONFIRMED);
        var consume = new ConsumeCommand(UUID.randomUUID(), ReservationMessages.CONSUME, active.orderId(),
            Instant.now(), new ConsumeData(active.reservationId()));

        CatalogFixtures.publishCommand(rabbitFactory, consume);
        CatalogFixtures.publishCommand(rabbitFactory, consume);
        DeliveredAmqpMessage consumed = awaitSingleOrderEvent(ReservationMessages.CONSUMED);

        assertEquals(active.reservationId().toString(), consumed.body().get("data").get("reservationId").asString());
        assertEquals("CONSUMIDA", reservationState(active.orderId()));
        assertEquals(3, stockColumn(active.variantId(), "stock_fisico"));
        assertEquals(0, stockColumn(active.variantId(), "stock_reservado"));
        assertTrue(CatalogFixtures.drainQueue(rabbitFactory, CatalogTestContainers.ORDERS_QUEUE).isEmpty());
    }

    @Test
    void releasesReservationOverBrokerRemovingOnlyReservedStock() {
        ActiveReservation active = reserveViaBroker(4, 2);

        CatalogFixtures.publishCommand(rabbitFactory, new ReleaseCommand(
            UUID.randomUUID(), ReservationMessages.RELEASE, active.orderId(), Instant.now(),
            new ReleaseData(active.reservationId(), "Cliente canceló pedido")));
        DeliveredAmqpMessage released = awaitSingleOrderEvent(ReservationMessages.RELEASED);

        assertEquals("Cliente canceló pedido", released.body().get("data").get("reason").asString());
        assertEquals("LIBERADA", reservationState(active.orderId()));
        assertEquals(4, stockColumn(active.variantId(), "stock_fisico"));
        assertEquals(0, stockColumn(active.variantId(), "stock_reservado"));
    }

    @Test
    void expiresReservationViaWorkerWithout15MinuteWaitAndPublishesExpiredEvent() {
        ActiveReservation active = reserveViaBroker(4, 2);
        expireReservationInDatabase(active.reservationId());

        expirationWorker.expire();
        DeliveredAmqpMessage expired = awaitSingleOrderEvent(ReservationMessages.EXPIRED);

        assertEquals(active.reservationId().toString(), expired.body().get("data").get("reservationId").asString());
        assertEquals("EXPIRADA", reservationState(active.orderId()));
        assertEquals(4, stockColumn(active.variantId(), "stock_fisico"));
        assertEquals(0, stockColumn(active.variantId(), "stock_reservado"));
    }

    @Test
    void expiresReservationOnLateConfirmationWithout15MinuteWaitAndPublishesExpiredEvent() {
        ActiveReservation active = reserveViaBroker(4, 2);
        expireReservationInDatabase(active.reservationId());

        CatalogFixtures.publishCommand(rabbitFactory, new ConfirmCommand(
            UUID.randomUUID(), ReservationMessages.CONFIRM, active.orderId(), Instant.now(),
            new ConfirmData(active.reservationId(), UUID.randomUUID())));
        DeliveredAmqpMessage expired = awaitSingleOrderEvent(ReservationMessages.EXPIRED);

        assertEquals(active.reservationId().toString(), expired.body().get("data").get("reservationId").asString());
        assertEquals("EXPIRADA", reservationState(active.orderId()));
        assertEquals(0, stockColumn(active.variantId(), "stock_reservado"));
        assertFalse(CatalogFixtures.drainQueue(rabbitFactory, CatalogTestContainers.ORDERS_QUEUE).stream()
            .anyMatch(msg -> ReservationMessages.CONFIRMED.equals(msg.type())));
    }

    @Test
    void routesInvalidCommandEnvelopeToNativeDlqWithoutPublishingEvents() {
        String messageId = UUID.randomUUID().toString();

        CatalogFixtures.publishRawCommand(rabbitFactory, ReservationMessages.RESERVE,
            messageId, UUID.randomUUID().toString(),
            ReservationMessages.RESERVE, "{}".getBytes(StandardCharsets.UTF_8));
        DeliveredAmqpMessage dlqMessage = awaitSingleDlqMessage();

        assertEquals(messageId, dlqMessage.messageId());
        assertTrue(CatalogFixtures.drainQueue(rabbitFactory, CatalogTestContainers.ORDERS_QUEUE).isEmpty());
    }

    @Test
    void routesInadmissibleConsumeOnActiveReservationToNativeDlqWithoutMutatingStock() {
        ActiveReservation active = reserveViaBroker(4, 1);
        UUID consumeMessageId = UUID.randomUUID();

        CatalogFixtures.publishCommand(rabbitFactory, new ConsumeCommand(
            consumeMessageId, ReservationMessages.CONSUME, active.orderId(), Instant.now(),
            new ConsumeData(active.reservationId())));
        DeliveredAmqpMessage dlqMessage = awaitSingleDlqMessage();

        assertEquals(consumeMessageId.toString(), dlqMessage.messageId());
        assertEquals("ACTIVA", reservationState(active.orderId()));
        assertEquals(4, stockColumn(active.variantId(), "stock_fisico"));
        assertEquals(1, stockColumn(active.variantId(), "stock_reservado"));
        assertTrue(CatalogFixtures.drainQueue(rabbitFactory, CatalogTestContainers.ORDERS_QUEUE).isEmpty());
    }

    private ActiveReservation reserveViaBroker(int physical, int quantity) {
        var variant = CatalogFixtures.insertVariant(
            CatalogTestContainers.adminJdbc(), Status.PUBLISHED, Status.PUBLISHED, 19900L, physical, 0);
        UUID orderId = UUID.randomUUID();
        CatalogFixtures.publishCommand(rabbitFactory, CatalogFixtures.reserveCommand(
            orderId, Instant.now().plusSeconds(300),
            List.of(new ReserveLine(variant.variantId(), quantity, 19900L))));
        DeliveredAmqpMessage created = awaitSingleOrderEvent(ReservationMessages.CREATED);
        UUID reservationId = UUID.fromString(created.body().get("data").get("reservationId").asString());
        return new ActiveReservation(orderId, reservationId, variant.variantId());
    }

    private void expireReservationInDatabase(UUID reservationId) {
        CatalogTestContainers.adminJdbc().update("""
            UPDATE app.reserva
            SET creado_en = clock_timestamp() - interval '15 minutes 1 second',
                expira_en = clock_timestamp() - interval '1 second'
            WHERE id = ?
            """, reservationId);
    }

    private DeliveredAmqpMessage awaitSingleOrderEvent(String expectedType) {
        var collected = new ArrayList<DeliveredAmqpMessage>();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            collected.addAll(CatalogFixtures.drainQueue(rabbitFactory, CatalogTestContainers.ORDERS_QUEUE));
            assertFalse(collected.isEmpty());
        });
        assertEquals(1, collected.size());
        assertEquals(expectedType, collected.getFirst().type());
        return collected.getFirst();
    }

    private DeliveredAmqpMessage awaitSingleDlqMessage() {
        var collected = new ArrayList<DeliveredAmqpMessage>();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            collected.addAll(CatalogFixtures.drainQueue(rabbitFactory, CatalogTestContainers.COMMANDS_DLQ));
            assertFalse(collected.isEmpty());
        });
        assertEquals(1, collected.size());
        return collected.getFirst();
    }

    private String reservationState(UUID orderId) {
        return appJdbc.queryForObject(
            "SELECT estado FROM app.reserva WHERE order_id = ?", String.class, orderId);
    }

    private int stockColumn(UUID variantId, String column) {
        return appJdbc.queryForObject(
            "SELECT " + column + " FROM app.inventario WHERE variante_id = ?", Integer.class, variantId);
    }

    private record ActiveReservation(UUID orderId, UUID reservationId, UUID variantId) {
    }
}
