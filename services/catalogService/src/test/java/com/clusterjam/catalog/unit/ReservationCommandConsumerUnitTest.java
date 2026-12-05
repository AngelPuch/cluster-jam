package com.clusterjam.catalog.unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.clusterjam.catalog.application.reservations.InvalidReservationMessage;
import com.clusterjam.catalog.application.reservations.ReservationLifecycleService;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ConfirmData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveCommand;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveData;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveLine;
import com.clusterjam.catalog.application.reservations.ReservationService;
import com.clusterjam.catalog.interfaces.messaging.ReservationCommandConsumer;
import com.clusterjam.catalog.interfaces.messaging.ReservationMessageReader;
import com.rabbitmq.client.Channel;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.databind.json.JsonMapper;

@Tag("unit")
class ReservationCommandConsumerUnitTest {
    private static ValidatorFactory validatorFactory;
    private static JsonMapper json;
    private static ReservationMessageReader reader;

    @BeforeAll
    static void setUp() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        json = new JsonMapper();
        reader = new ReservationMessageReader(json, validatorFactory.getValidator());
    }

    @AfterAll
    static void tearDown() {
        validatorFactory.close();
    }

    @Test
    void acknowledgesStrictlyAfterServiceCommits() throws Exception {
        ReservationService reservations = mock(ReservationService.class);
        ReservationLifecycleService lifecycle = mock(ReservationLifecycleService.class);
        Channel channel = mock(Channel.class);
        var consumer = new ReservationCommandConsumer(reader, reservations, lifecycle);
        ReserveCommand command = validReserveCommand();
        Message message = amqpMessage(7L, ReservationMessages.COMMANDS_EXCHANGE, command.type(),
            command.messageId().toString(), command.orderId().toString(), command.type(),
            json.writeValueAsBytes(command));

        consumer.receive(message, channel);

        InOrder order = inOrder(reservations, channel);
        order.verify(reservations).reserve(command);
        order.verify(channel).basicAck(7L, false);
        verify(channel, never()).basicReject(7L, false);
    }

    @Test
    void rejectsWithoutRequeueWhenReceivedExchangeDoesNotMatch() throws Exception {
        ReservationService reservations = mock(ReservationService.class);
        ReservationLifecycleService lifecycle = mock(ReservationLifecycleService.class);
        Channel channel = mock(Channel.class);
        var consumer = new ReservationCommandConsumer(reader, reservations, lifecycle);
        ReserveCommand command = validReserveCommand();
        Message wrongExchange = amqpMessage(1L, "wrong.exchange", command.type(),
            command.messageId().toString(), command.orderId().toString(), command.type(),
            json.writeValueAsBytes(command));

        consumer.receive(wrongExchange, channel);

        verify(channel).basicReject(1L, false);
        verifyNoInteractions(reservations, lifecycle);
    }

    @Test
    void rejectsWithoutRequeueWhenCorrelationIdDoesNotMatchOrderId() throws Exception {
        ReservationService reservations = mock(ReservationService.class);
        ReservationLifecycleService lifecycle = mock(ReservationLifecycleService.class);
        Channel channel = mock(Channel.class);
        var consumer = new ReservationCommandConsumer(reader, reservations, lifecycle);
        ReserveCommand command = validReserveCommand();
        Message wrongCorrelation = amqpMessage(2L, ReservationMessages.COMMANDS_EXCHANGE, command.type(),
            command.messageId().toString(), UUID.randomUUID().toString(), command.type(),
            json.writeValueAsBytes(command));

        consumer.receive(wrongCorrelation, channel);

        verify(channel).basicReject(2L, false);
        verifyNoInteractions(reservations, lifecycle);
    }

    @Test
    void rejectsInvalidBusinessOperationImmediatelyWithoutTechnicalRetries() throws Exception {
        ReservationService reservations = mock(ReservationService.class);
        ReservationLifecycleService lifecycle = mock(ReservationLifecycleService.class);
        doThrow(new InvalidReservationMessage()).when(lifecycle).transition(any());
        Channel channel = mock(Channel.class);
        var consumer = new ReservationCommandConsumer(reader, reservations, lifecycle);
        var confirm = new ConfirmCommand(UUID.randomUUID(), ReservationMessages.CONFIRM, UUID.randomUUID(),
            Instant.now(), new ConfirmData(UUID.randomUUID(), UUID.randomUUID()));
        Message message = amqpMessage(9L, ReservationMessages.COMMANDS_EXCHANGE, confirm.type(),
            confirm.messageId().toString(), confirm.orderId().toString(), confirm.type(),
            json.writeValueAsBytes(confirm));

        consumer.receive(message, channel);

        verify(lifecycle, times(1)).transition(confirm);
        verify(channel).basicReject(9L, false);
        verify(channel, never()).basicAck(9L, false);
    }

    @Test
    void retriesTransientFailureAndAcksWhenSubsequentAttemptSucceeds() throws Exception {
        ReservationService reservations = mock(ReservationService.class);
        var attempts = new AtomicInteger();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("Transient DB lock");
            }
            return null;
        }).when(reservations).reserve(any());
        ReservationLifecycleService lifecycle = mock(ReservationLifecycleService.class);
        Channel channel = mock(Channel.class);
        var consumer = new ReservationCommandConsumer(reader, reservations, lifecycle);
        ReserveCommand command = validReserveCommand();
        Message message = amqpMessage(11L, ReservationMessages.COMMANDS_EXCHANGE, command.type(),
            command.messageId().toString(), command.orderId().toString(), command.type(),
            json.writeValueAsBytes(command));

        consumer.receive(message, channel);

        assertEquals(2, attempts.get());
        verify(channel).basicAck(11L, false);
        verify(channel, never()).basicReject(11L, false);
    }

    @Test
    void exhaustsThreeAttemptsOnPersistentTechnicalFailureAndRejectsWithoutRequeue() throws Exception {
        ReservationService reservations = mock(ReservationService.class);
        doThrow(new IllegalStateException("PostgreSQL unavailable")).when(reservations).reserve(any());
        ReservationLifecycleService lifecycle = mock(ReservationLifecycleService.class);
        Channel channel = mock(Channel.class);
        var consumer = new ReservationCommandConsumer(reader, reservations, lifecycle);
        ReserveCommand command = validReserveCommand();
        Message message = amqpMessage(15L, ReservationMessages.COMMANDS_EXCHANGE, command.type(),
            command.messageId().toString(), command.orderId().toString(), command.type(),
            json.writeValueAsBytes(command));

        consumer.receive(message, channel);

        verify(reservations, times(3)).reserve(command);
        verify(channel).basicReject(15L, false);
        verify(channel, never()).basicAck(15L, false);
    }

    @Test
    void rejectsMalformedJsonBodyWithoutRequeue() throws Exception {
        ReservationService reservations = mock(ReservationService.class);
        ReservationLifecycleService lifecycle = mock(ReservationLifecycleService.class);
        Channel channel = mock(Channel.class);
        var consumer = new ReservationCommandConsumer(reader, reservations, lifecycle);
        Message malformed = amqpMessage(21L, ReservationMessages.COMMANDS_EXCHANGE, ReservationMessages.RESERVE,
            UUID.randomUUID().toString(), UUID.randomUUID().toString(), ReservationMessages.RESERVE,
            "{".getBytes(StandardCharsets.UTF_8));

        consumer.receive(malformed, channel);

        verify(channel).basicReject(21L, false);
        verifyNoInteractions(reservations, lifecycle);
    }

    private ReserveCommand validReserveCommand() {
        return new ReserveCommand(
            UUID.randomUUID(),
            ReservationMessages.RESERVE,
            UUID.randomUUID(),
            Instant.parse("2026-12-01T10:00:00Z"),
            new ReserveData(
                Instant.parse("2026-12-01T10:05:00Z"),
                List.of(new ReserveLine(UUID.randomUUID(), 2, 19900L))));
    }

    private Message amqpMessage(
        long tag, String exchange, String routingKey, String messageId,
        String correlationId, String type, byte[] body
    ) {
        var properties = new MessageProperties();
        properties.setDeliveryTag(tag);
        properties.setReceivedExchange(exchange);
        properties.setReceivedRoutingKey(routingKey);
        properties.setMessageId(messageId);
        properties.setCorrelationId(correlationId);
        properties.setType(type);
        return new Message(body, properties);
    }
}
