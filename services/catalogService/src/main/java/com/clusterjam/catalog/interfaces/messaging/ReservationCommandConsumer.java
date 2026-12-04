package com.clusterjam.catalog.interfaces.messaging;

import java.io.IOException;

import com.clusterjam.catalog.application.reservations.InvalidReservationMessage;
import com.clusterjam.catalog.application.reservations.ReservationLifecycleService;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationMessages.Command;
import com.clusterjam.catalog.application.reservations.ReservationMessages.ReserveCommand;
import com.clusterjam.catalog.application.reservations.ReservationService;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;

public final class ReservationCommandConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationCommandConsumer.class);
    private static final int MAX_DELIVERY_ATTEMPTS = 3;
    private static final long RETRY_BACKOFF_MS = 1000L;

    private final ReservationMessageReader reader;
    private final ReservationService service;
    private final ReservationLifecycleService lifecycle;

    public ReservationCommandConsumer(
        ReservationMessageReader reader, ReservationService service, ReservationLifecycleService lifecycle
    ) {
        this.reader = reader;
        this.service = service;
        this.lifecycle = lifecycle;
    }

    public void receive(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        Command command;
        try {
            command = parseAndVerifyEnvelope(message);
        } catch (InvalidReservationMessage invalid) {
            LOG.warn("catalog_reservation_invalid_message");
            channel.basicReject(tag, false);
            return;
        }

        if (!executeWithRetries(command, channel, tag)) {
            return;
        }
        // Spring's transactional service proxy has committed before this call returns.
        channel.basicAck(tag, false);
        LOG.atInfo().addKeyValue("message_id", command.messageId())
            .addKeyValue("order_id", command.orderId()).log("catalog_reservation_committed");
    }

    private Command parseAndVerifyEnvelope(Message message) {
        var properties = message.getMessageProperties();
        Command command = reader.readCommand(message.getBody(), properties.getReceivedRoutingKey());
        if (!ReservationMessages.COMMANDS_EXCHANGE.equals(properties.getReceivedExchange())
            || !command.messageId().toString().equalsIgnoreCase(properties.getMessageId())
            || !command.orderId().toString().equalsIgnoreCase(properties.getCorrelationId())
            || !command.type().equals(properties.getType())) {
            throw new InvalidReservationMessage();
        }
        return command;
    }

    private boolean executeWithRetries(Command command, Channel channel, long tag) throws IOException {
        for (int attempt = 1; attempt <= MAX_DELIVERY_ATTEMPTS; attempt++) {
            try {
                dispatchCommand(command);
                return true;
            } catch (InvalidReservationMessage invalidState) {
                reject(channel, tag, command, "catalog_reservation_invalid_operation");
                return false;
            } catch (RuntimeException technical) {
                if (attempt == MAX_DELIVERY_ATTEMPTS) {
                    reject(channel, tag, command, "catalog_reservation_retries_exhausted");
                    return false;
                }
                sleepBeforeRetry();
            }
        }
        return false;
    }

    private void dispatchCommand(Command command) {
        if (command instanceof ReserveCommand reserve) {
            service.reserve(reserve);
        } else {
            lifecycle.transition(command);
        }
    }

    private void reject(Channel channel, long tag, Command command, String event) throws IOException {
        LOG.atWarn().addKeyValue("message_id", command.messageId())
            .addKeyValue("order_id", command.orderId()).log(event);
        channel.basicReject(tag, false);
    }

    private void sleepBeforeRetry() throws IOException {
        try {
            Thread.sleep(RETRY_BACKOFF_MS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Reservation delivery interrupted", interrupted);
        }
    }
}
