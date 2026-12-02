package io.github.fatahillah.walletledger.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The outbox publisher, created only when {@code app.outbox.publisher.enabled=true}
 * (OUTBOX_PUBLISHER_ENABLED). When it is off, no Kafka client exists and the app never connects to
 * Kafka; events simply stay in the outbox.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("app.outbox.publisher.enabled")
@EnableConfigurationProperties(OutboxPublisherProperties.class)
@EnableScheduling
class OutboxPublisherConfig {

  private static final Logger log = LoggerFactory.getLogger(OutboxPublisherConfig.class);

  @Bean(destroyMethod = "close")
  KafkaEventSender outboxEventSender(OutboxPublisherProperties properties) {
    log.info(
        "Outbox publisher enabled: topic {}, batch size {}",
        properties.topic(),
        properties.batchSize());
    return KafkaEventSender.create(properties);
  }

  @Bean
  OutboxPublisher outboxPublisher(
      JdbcClient jdbc,
      EventSender sender,
      TransactionTemplate transactions,
      OutboxPublisherProperties properties) {
    return new OutboxPublisher(new OutboxStore(jdbc), sender, transactions, properties);
  }
}
