package io.github.fatahillah.walletledger.support;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One Kafka broker (KRaft, single node) per test JVM, started on first use. Automatic topic
 * creation is off, as on the real broker, so every topic is created explicitly.
 */
public final class KafkaBroker {

  /**
   * The exact image wallet-risk-service runs ({@code compose.yaml} there: {@code
   * apache/kafka:4.4.0}). Written only here: this repo's compose has no Kafka.
   */
  public static final String IMAGE = "apache/kafka:4.4.0";

  private static KafkaContainer container;

  private KafkaBroker() {}

  public static synchronized KafkaContainer container() {
    if (container == null) {
      container =
          new KafkaContainer(DockerImageName.parse(IMAGE))
              .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
      container.start();
    }
    return container;
  }

  public static String bootstrapServers() {
    return container().getBootstrapServers();
  }

  public static void createTopic(String name, int partitions) {
    try (Admin admin = admin()) {
      admin.createTopics(List.of(new NewTopic(name, partitions, (short) 1))).all().get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    } catch (ExecutionException e) {
      throw new IllegalStateException(e);
    }
  }

  public static Set<String> topics() {
    try (Admin admin = admin()) {
      return admin.listTopics().names().get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    } catch (ExecutionException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Freezes the broker's processes: clients time out as if it were down. Ports and data stay. */
  public static void pause() {
    var c = container();
    c.getDockerClient().pauseContainerCmd(c.getContainerId()).exec();
  }

  public static void unpause() {
    var c = container();
    c.getDockerClient().unpauseContainerCmd(c.getContainerId()).exec();
  }

  /**
   * Every record now on the topic, each partition in offset order (so per key, in the order the
   * broker stored them).
   */
  public static List<ConsumerRecord<String, String>> readAll(String topic) {
    Properties config = new Properties();
    config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers());
    config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    try (var consumer = new KafkaConsumer<String, String>(config)) {
      List<TopicPartition> partitions =
          consumer.partitionsFor(topic).stream()
              .map(p -> new TopicPartition(topic, p.partition()))
              .sorted(Comparator.comparingInt(TopicPartition::partition))
              .toList();
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      Map<TopicPartition, Long> end = consumer.endOffsets(partitions);

      List<ConsumerRecord<String, String>> records = new ArrayList<>();
      long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      while (partitions.stream().anyMatch(p -> consumer.position(p) < end.get(p))) {
        if (System.nanoTime() > deadline) {
          throw new IllegalStateException("Timed out reading " + topic);
        }
        consumer.poll(Duration.ofMillis(200)).forEach(records::add);
      }
      return records.stream()
          .sorted(
              Comparator.<ConsumerRecord<String, String>>comparingInt(ConsumerRecord::partition)
                  .thenComparingLong(ConsumerRecord::offset))
          .toList();
    }
  }

  private static Admin admin() {
    return Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers()));
  }
}
