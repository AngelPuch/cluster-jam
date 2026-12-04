package com.clusterjam.catalog.infrastructure.config;

import com.clusterjam.catalog.application.reservations.ReservationLifecycleService;
import com.clusterjam.catalog.application.reservations.ReservationMessages;
import com.clusterjam.catalog.application.reservations.ReservationService;
import com.clusterjam.catalog.interfaces.messaging.ReservationCommandConsumer;
import com.clusterjam.catalog.interfaces.messaging.ReservationMessageReader;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "catalog.messaging.enabled", havingValue = "true")
public class ReservationMessagingConfiguration {

    private static final int CONCURRENT_CONSUMERS = 1;
    private static final int PREFETCH_COUNT = 1;
    private static final long RECOVERY_INTERVAL_MS = 5000L;

    @Bean
    SimpleMessageListenerContainer reservationCommandsContainer(
        ConnectionFactory connectionFactory, ReservationMessageReader reader,
        ReservationService service, ReservationLifecycleService lifecycle
    ) {
        var container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(ReservationMessages.COMMANDS_QUEUE);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setConcurrentConsumers(CONCURRENT_CONSUMERS);
        container.setPrefetchCount(PREFETCH_COUNT);
        container.setDeBatchingEnabled(false);
        container.setAutoDeclare(false);
        container.setMissingQueuesFatal(true);
        container.setRecoveryInterval(RECOVERY_INTERVAL_MS);
        container.setErrorHandler(error -> LoggerFactory.getLogger(ReservationMessagingConfiguration.class)
            .warn("catalog_reservation_delivery_failed"));
        var consumer = new ReservationCommandConsumer(reader, service, lifecycle);
        container.setMessageListener((ChannelAwareMessageListener) consumer::receive);
        return container;
    }
}
