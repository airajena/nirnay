package io.github.airajena.nirnay.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.backoff.ExponentialBackOff;

/** Outbox and error handling, the same for both services. Needs a {@link Clock}. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class MessagingConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(MessagingConfiguration.class);
    private static final int PARTITIONS = 6;

    @Bean
    MessageCodec messageCodec() {
        return new MessageCodec();
    }

    @Bean
    Outbox outbox(JdbcClient jdbc, MessageCodec codec) {
        return new Outbox(jdbc, codec);
    }

    @Bean
    OutboxPublisher outboxPublisher(
            Outbox outbox, KafkaTemplate<String, String> kafka, TransactionTemplate transaction, Clock clock) {
        return new OutboxPublisher(outbox, kafka::send, transaction, clock);
    }

    @Bean
    MessagingMetrics messagingMetrics(Outbox outbox, JdbcClient jdbc, MeterRegistry registry, Clock clock) {
        return new MessagingMetrics(outbox, jdbc, registry, clock);
    }

    @Bean
    NewTopics topics() {
        return new NewTopics(
                TopicBuilder.name(Topics.BANK_COMMANDS).partitions(PARTITIONS).build(),
                TopicBuilder.name(Topics.BANK_FACTS).partitions(PARTITIONS).build(),
                TopicBuilder.name(Topics.dead(Topics.BANK_COMMANDS))
                        .partitions(1)
                        .build(),
                TopicBuilder.name(Topics.dead(Topics.BANK_FACTS)).partitions(1).build());
    }

    /**
     * If the database is away, the same message is tried until it works: it is fine, we are not. Everything else would
     * fail for ever, so it goes to the dead topic with its reason and does not block the messages behind it.
     */
    @Bean
    CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka, MessagingMetrics metrics) {
        var recoverer = new DeadLetterPublishingRecoverer(
                kafka, (message, _) -> new TopicPartition(Topics.dead(message.topic()), -1));
        ExponentialBackOff pause = new ExponentialBackOff(200, 2);
        pause.setMaxInterval(5_000);
        DefaultErrorHandler handler = new DefaultErrorHandler(
                (message, reason) -> {
                    LOG.error("a message goes to {}", Topics.dead(message.topic()), reason);
                    recoverer.accept(message, reason);
                    metrics.dead(message.topic()).increment();
                },
                pause);
        handler.defaultFalse(false);
        handler.addRetryableExceptions(
                DataAccessResourceFailureException.class,
                TransientDataAccessException.class,
                RecoverableDataAccessException.class,
                TransactionException.class);
        return handler;
    }
}
