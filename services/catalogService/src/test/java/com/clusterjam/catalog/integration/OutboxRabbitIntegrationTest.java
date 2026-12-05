package com.clusterjam.catalog.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.clusterjam.catalog.application.outbox.OutboxEvent;
import com.clusterjam.catalog.application.outbox.OutboxPublicationFailure;
import com.clusterjam.catalog.application.outbox.OutboxPublicationService;
import com.clusterjam.catalog.application.ports.OutboxStore;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ResultMessage;
import com.clusterjam.catalog.infrastructure.messaging.RabbitMqCatalogEventPublisher;
import com.clusterjam.catalog.support.CatalogFixtures;
import com.clusterjam.catalog.support.CatalogFixtures.DeliveredAmqpMessage;
import com.clusterjam.catalog.support.CatalogTestContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Tag("integration")
@SpringBootTest(properties = {
    "catalog.messaging.enabled=false",
    "catalog.outbox.enabled=false",
    "catalog.reservations.expiration-enabled=false",
    "catalog.photos.cleanup-delay-ms=3600000"
})
class OutboxRabbitIntegrationTest {
    private static final JsonMapper JSON = new JsonMapper();

    @Autowired
    private OutboxPublicationService publications;

    @Autowired
    private OutboxStore outboxStore;

    @Autowired
    private JdbcOperations appJdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CatalogTestContainers.registerPostgres(registry);
        CatalogTestContainers.registerRabbit(registry);
    }

    @BeforeEach
    void resetState() {
        CatalogTestContainers.resetDatabase();
        CatalogTestContainers.purgeRabbitQueues();
    }

    @Test
    void publishesPendingEventToBoundQueueAndMarksPublished() {
        OutboxEvent event = insertPendingOutbox(ReservationMessages.REJECTED);

        UUID publishedId = publications.publishNext().orElseThrow();
        List<DeliveredAmqpMessage> delivered = CatalogFixtures.drainQueue(
            CatalogTestContainers.adminRabbitConnectionFactory(), CatalogTestContainers.ORDERS_QUEUE);

        assertEquals(event.messageId(), publishedId);
        assertOutboxState(event.messageId(), "PUBLISHED");
        assertEquals(1, delivered.size());
        assertEquals(event.messageId().toString(), delivered.getFirst().messageId());
        assertEquals(event.orderId().toString(), delivered.getFirst().correlationId());
        assertEquals(2, delivered.getFirst().deliveryMode());
    }

    @Test
    void holdsNoKeyUpdateLockAllowingForeignKeyShareChecksAndBlockingCompetingWriters() {
        OutboxEvent event = insertPendingOutbox(ReservationMessages.REJECTED);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            OutboxEvent locked = outboxStore.nextPending().orElseThrow();
            assertEquals(event.messageId(), locked.messageId());
            try (var other = CatalogTestContainers.adminDataSource().getConnection()) {
                try (var writerCheck = other.prepareStatement(
                    "SELECT id FROM app.outbox_catalogo WHERE id = ? FOR UPDATE NOWAIT")) {
                    writerCheck.setObject(1, event.messageId());
                    SQLException lockedError = assertThrows(SQLException.class, writerCheck::executeQuery);
                    assertEquals("55P03", lockedError.getSQLState());
                }
                try (var fkReaderCheck = other.prepareStatement(
                    "SELECT id FROM app.outbox_catalogo WHERE id = ? FOR KEY SHARE NOWAIT")) {
                    fkReaderCheck.setObject(1, event.messageId());
                    try (var rows = fkReaderCheck.executeQuery()) {
                        assertTrue(rows.next());
                    }
                }
            } catch (SQLException sqlFailure) {
                throw new IllegalStateException(sqlFailure);
            }
        });
    }

    @Test
    void keepsPendingOnUnroutableEventAndPublishesSameMessageIdAfterBindingIsAdded() throws Exception {
        String unroutableKey = "test.catalog.unroutable." + UUID.randomUUID();
        OutboxEvent event = insertPendingOutbox(unroutableKey);

        OutboxPublicationFailure failure = assertThrows(OutboxPublicationFailure.class,
            () -> publications.publishNext());
        assertEquals(OutboxPublicationFailure.CODE_EVENT_UNROUTABLE, failure.getMessage());
        assertOutboxState(event.messageId(), "PENDING");

        try (var conn = CatalogTestContainers.adminRabbitConnectionFactory().newConnection();
             var channel = conn.createChannel()) {
            String tempQueue = channel.queueDeclare("", false, true, true, null).getQueue();
            channel.queueBind(tempQueue, ReservationMessages.EVENTS_EXCHANGE, unroutableKey);

            UUID publishedId = publications.publishNext().orElseThrow();
            List<DeliveredAmqpMessage> delivered = CatalogFixtures.drainQueue(channel, tempQueue);

            assertEquals(event.messageId(), publishedId);
            assertOutboxState(event.messageId(), "PUBLISHED");
            assertEquals(1, delivered.size());
            assertEquals(event.messageId().toString(), delivered.getFirst().messageId());
        }
    }

    @Test
    void keepsPendingWhenBrokerIsUnavailableAndPublishesOnRecovery() throws Exception {
        OutboxEvent event = insertPendingOutbox(ReservationMessages.REJECTED);
        int closedPort;
        try (var probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closedPort = probe.getLocalPort();
        }
        var disconnectedFactory = new CachingConnectionFactory("127.0.0.1", closedPort);
        disconnectedFactory.setConnectionTimeout(300);
        disconnectedFactory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        disconnectedFactory.setPublisherReturns(true);
        var failingTemplate = new RabbitTemplate(disconnectedFactory);
        failingTemplate.setMandatory(true);
        var disconnectedService = new OutboxPublicationService(
            outboxStore, new RabbitMqCatalogEventPublisher(failingTemplate));

        try {
            assertThrows(OutboxPublicationFailure.class, () ->
                new TransactionTemplate(transactionManager).execute(status -> disconnectedService.publishNext()));
        } finally {
            disconnectedFactory.destroy();
        }
        assertOutboxState(event.messageId(), "PENDING");

        UUID publishedId = publications.publishNext().orElseThrow();
        List<DeliveredAmqpMessage> delivered = CatalogFixtures.drainQueue(
            CatalogTestContainers.adminRabbitConnectionFactory(), CatalogTestContainers.ORDERS_QUEUE);

        assertEquals(event.messageId(), publishedId);
        assertOutboxState(event.messageId(), "PUBLISHED");
        assertEquals(1, delivered.size());
        assertEquals(event.messageId().toString(), delivered.getFirst().messageId());
        assertEquals(ReservationMessages.REJECTED, delivered.getFirst().type());
    }

    private OutboxEvent insertPendingOutbox(String routingKey) {
        UUID id = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String body = JSON.writeValueAsString(
            new ResultMessage(id, routingKey, orderId, Instant.now(), Map.of("reason", "OUT_OF_STOCK")));
        CatalogTestContainers.adminJdbc().update("""
            INSERT INTO app.outbox_catalogo(id, exchange, routing_key, cuerpo)
            VALUES (?, ?, ?, CAST(? AS jsonb))
            """, id, ReservationMessages.EVENTS_EXCHANGE, routingKey, body);
        return new OutboxEvent(id, orderId, ReservationMessages.EVENTS_EXCHANGE, routingKey, body);
    }

    private void assertOutboxState(UUID id, String expected) {
        appJdbc.queryForObject("SELECT estado, publicado_en FROM app.outbox_catalogo WHERE id = ?", (row, index) -> {
            assertEquals(expected, row.getString("estado"));
            if ("PENDING".equals(expected)) {
                assertNull(row.getTimestamp("publicado_en"));
            } else {
                assertNotNull(row.getTimestamp("publicado_en"));
            }
            return true;
        }, id);
    }
}
