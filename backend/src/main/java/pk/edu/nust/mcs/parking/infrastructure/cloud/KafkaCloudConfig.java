package pk.edu.nust.mcs.parking.infrastructure.cloud;

import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

/**
 * Configures non-blocking Kafka producer beans and topic declarations for KRaft mode
 * when {@code parking.kafka.enabled=true}.
 */
@Configuration
@ConditionalOnProperty(name = "parking.kafka.enabled", havingValue = "true")
public class KafkaCloudConfig {

    @Value("${spring.kafka.bootstrap-servers:localhost:9092}")
    private String bootstrapServers;

    @Value("${parking.kafka.topic.gate-events:parking.gate-events}")
    private String gateEventsTopic;

    @Value("${parking.kafka.topic.slot-updates:parking.slot-updates}")
    private String slotUpdatesTopic;

    @Value("${parking.kafka.topic.alerts:parking.alerts}")
    private String alertsTopic;

    @Value("${parking.kafka.topic.replay:parking.replay}")
    private String replayTopic;

    @Value("${parking.kafka.topic.vision-jobs-requested:vision.jobs.requested}")
    private String visionJobsRequestedTopic;

    @Value("${parking.kafka.topic.vision-jobs-completed:vision.jobs.completed}")
    private String visionJobsCompletedTopic;

    @Bean
    public KafkaAdmin kafkaAdmin() {
        Map<String, Object> configs = new HashMap<>();
        configs.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        configs.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
        KafkaAdmin admin = new KafkaAdmin(configs);
        // Never block Spring Boot startup if Kafka KRaft broker is still initializing
        admin.setFatalIfBrokerNotAvailable(false);
        return admin;
    }

    @Bean
    public ProducerFactory<String, String> kafkaProducerFactory() {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.ACKS_CONFIG, "1");
        props.put(ProducerConfig.RETRIES_CONFIG, 3);
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 3000);
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10000);
        return new DefaultKafkaProducerFactory<>(props);
    }

    @Bean
    public KafkaTemplate<String, String> kafkaTemplate(ProducerFactory<String, String> producerFactory) {
        return new KafkaTemplate<>(producerFactory);
    }

    @Bean
    public NewTopic gateEventsTopic() {
        return TopicBuilder.name(gateEventsTopic).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic slotUpdatesTopic() {
        return TopicBuilder.name(slotUpdatesTopic).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic alertsTopic() {
        return TopicBuilder.name(alertsTopic).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic replayTopic() {
        return TopicBuilder.name(replayTopic).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic visionJobsRequestedTopic() {
        return TopicBuilder.name(visionJobsRequestedTopic).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic visionJobsCompletedTopic() {
        return TopicBuilder.name(visionJobsCompletedTopic).partitions(3).replicas(1).build();
    }
}
