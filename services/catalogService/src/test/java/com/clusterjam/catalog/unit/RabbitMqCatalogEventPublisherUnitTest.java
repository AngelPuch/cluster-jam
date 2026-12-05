package com.clusterjam.catalog.unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import com.clusterjam.catalog.application.outbox.OutboxEvent;
import com.clusterjam.catalog.application.outbox.OutboxPublicationFailure;
import com.clusterjam.catalog.infrastructure.messaging.RabbitMqCatalogEventPublisher;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

@Tag("unit")
class RabbitMqCatalogEventPublisherUnitTest {
    @Test
    void publishesPersistentJsonPreservingMessageIdCorrelationIdAndType() {
        var template = new StubRabbitTemplate(StubMode.ACK);
        var publisher = new RabbitMqCatalogEventPublisher(template);
        OutboxEvent event = sampleEvent();

        publisher.publish(event);

        assertEquals(event.exchange(), template.exchange);
        assertEquals(event.type(), template.routingKey);
        var properties = template.sent.getMessageProperties();
        assertEquals(event.messageId().toString(), properties.getMessageId());
        assertEquals(event.orderId().toString(), properties.getCorrelationId());
        assertEquals(event.type(), properties.getType());
        assertEquals("application/json", properties.getContentType());
        assertEquals("UTF-8", properties.getContentEncoding());
        assertEquals(MessageDeliveryMode.PERSISTENT, properties.getDeliveryMode());
        assertArrayEquals(event.body().getBytes(StandardCharsets.UTF_8), template.sent.getBody());
    }

    @Test
    void throwsBrokerNackWhenConfirmIsNegative() {
        var publisher = new RabbitMqCatalogEventPublisher(new StubRabbitTemplate(StubMode.NACK));
        OutboxEvent event = sampleEvent();

        OutboxPublicationFailure failure = assertThrows(OutboxPublicationFailure.class,
            () -> publisher.publish(event));

        assertEquals(event.messageId(), failure.messageId());
        assertEquals(OutboxPublicationFailure.CODE_BROKER_NACK, failure.getMessage());
    }

    @Test
    void throwsEventUnroutableWhenMandatoryReturnIsPresent() {
        var publisher = new RabbitMqCatalogEventPublisher(new StubRabbitTemplate(StubMode.RETURN));
        OutboxEvent event = sampleEvent();

        OutboxPublicationFailure failure = assertThrows(OutboxPublicationFailure.class,
            () -> publisher.publish(event));

        assertEquals(event.messageId(), failure.messageId());
        assertEquals(OutboxPublicationFailure.CODE_EVENT_UNROUTABLE, failure.getMessage());
    }

    @Test
    void throwsConfirmUnavailableWhenConfirmTimesOut() {
        var publisher = new RabbitMqCatalogEventPublisher(new StubRabbitTemplate(StubMode.TIMEOUT));
        OutboxEvent event = sampleEvent();

        OutboxPublicationFailure failure = assertThrows(OutboxPublicationFailure.class,
            () -> publisher.publish(event));

        assertEquals(event.messageId(), failure.messageId());
        assertEquals(OutboxPublicationFailure.CODE_CONFIRM_UNAVAILABLE, failure.getMessage());
    }

    @Test
    void throwsBrokerUnavailableWhenRabbitTemplateThrowsAmqpException() {
        RabbitTemplate failingTemplate = mock(RabbitTemplate.class);
        doThrow(new AmqpConnectException(new java.io.IOException("Connection refused")))
            .when(failingTemplate).send(anyString(), anyString(), any(Message.class), any(CorrelationData.class));
        var publisher = new RabbitMqCatalogEventPublisher(failingTemplate);
        OutboxEvent event = sampleEvent();

        OutboxPublicationFailure failure = assertThrows(OutboxPublicationFailure.class,
            () -> publisher.publish(event));

        assertEquals(event.messageId(), failure.messageId());
        assertEquals(OutboxPublicationFailure.CODE_BROKER_UNAVAILABLE, failure.getMessage());
    }

    private OutboxEvent sampleEvent() {
        UUID id = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        String type = "catalog.inventory.reservation-rejected.v1";
        String body = """
            {"messageId":"%s","type":"%s","orderId":"%s","occurredAt":"2026-11-25T18:00:00Z",
             "data":{"reason":"OUT_OF_STOCK"}}
            """.formatted(id, type, order);
        return new OutboxEvent(id, order, "catalog.events", type, body);
    }

    private enum StubMode {
        ACK, NACK, RETURN, TIMEOUT
    }

    private static final class StubRabbitTemplate extends RabbitTemplate {
        private final StubMode mode;
        private Message sent;
        private String exchange;
        private String routingKey;

        private StubRabbitTemplate(StubMode mode) {
            this.mode = mode;
        }

        @Override
        public void send(String exchange, String routingKey, Message message, CorrelationData correlation) {
            this.sent = message;
            this.exchange = exchange;
            this.routingKey = routingKey;
            if (mode == StubMode.RETURN) {
                correlation.setReturned(new ReturnedMessage(message, 312, "NO_ROUTE", exchange, routingKey));
            }
            if (mode != StubMode.TIMEOUT) {
                correlation.getFuture().complete(new CorrelationData.Confirm(mode != StubMode.NACK, null));
            }
        }
    }
}
