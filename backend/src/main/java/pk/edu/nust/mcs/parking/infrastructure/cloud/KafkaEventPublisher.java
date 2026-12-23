package pk.edu.nust.mcs.parking.infrastructure.cloud;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import pk.edu.nust.mcs.parking.application.port.EventPublisher;
import pk.edu.nust.mcs.parking.domain.event.ParkingEvent;
import pk.edu.nust.mcs.parking.infrastructure.messaging.StompEventPublisher;
import tools.jackson.databind.ObjectMapper;

/**
 * Primary {@link EventPublisher} decorator active when {@code parking.kafka.enabled=true}.
 * Always delegates to {@link StompEventPublisher} for instant live WebSocket updates and
 * mirrors every committed event asynchronously to Apache Kafka (plus optional SNS escalation).
 */
@Component
@Primary
@ConditionalOnProperty(name = "parking.kafka.enabled", havingValue = "true")
public class KafkaEventPublisher implements EventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaEventPublisher.class);

    private final StompEventPublisher stompDelegate;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<SnsAlertNotifier> snsAlertNotifier;
    private final String gateEventsTopic;
    private final String slotUpdatesTopic;
    private final String alertsTopic;
    private final String replayTopic;
    private final String visionJobsRequestedTopic;
    private final String visionJobsCompletedTopic;

    public KafkaEventPublisher(
            StompEventPublisher stompDelegate,
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            ObjectProvider<SnsAlertNotifier> snsAlertNotifier,
            @Value("${parking.kafka.topic.gate-events:parking.gate-events}") String gateEventsTopic,
            @Value("${parking.kafka.topic.slot-updates:parking.slot-updates}") String slotUpdatesTopic,
            @Value("${parking.kafka.topic.alerts:parking.alerts}") String alertsTopic,
            @Value("${parking.kafka.topic.replay:parking.replay}") String replayTopic,
            @Value("${parking.kafka.topic.vision-jobs-requested:vision.jobs.requested}") String visionJobsRequestedTopic,
            @Value("${parking.kafka.topic.vision-jobs-completed:vision.jobs.completed}") String visionJobsCompletedTopic) {
        this.stompDelegate = stompDelegate;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.snsAlertNotifier = snsAlertNotifier;
        this.gateEventsTopic = gateEventsTopic;
        this.slotUpdatesTopic = slotUpdatesTopic;
        this.alertsTopic = alertsTopic;
        this.replayTopic = replayTopic;
        this.visionJobsRequestedTopic = visionJobsRequestedTopic;
        this.visionJobsCompletedTopic = visionJobsCompletedTopic;
    }

    @Override
    public void publish(ParkingEvent event) {
        stompDelegate.publish(event);
        String topic = routeDomainEventTopic(event);
        String key = String.valueOf(event.lotId());
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventType", event.getClass().getSimpleName());
        envelope.put("lotId", event.lotId());
        envelope.put("occurredAt", event.occurredAt());
        envelope.put("summary", ParkingEvent.describe(event));
        runAfterCommit(() -> sendJsonBestEffort(topic, key, envelope));
    }

    @Override
    public void publishSlotUpdate(SlotTopicUpdate update) {
        stompDelegate.publishSlotUpdate(update);
        runAfterCommit(() -> sendJsonBestEffort(slotUpdatesTopic, String.valueOf(update.lotId()), update));
    }

    @Override
    public void publishGateDisplay(GateDisplayUpdate update) {
        stompDelegate.publishGateDisplay(update);
        runAfterCommit(() -> sendJsonBestEffort(gateEventsTopic, update.gateId(), update));
    }

    @Override
    public void publishAlert(AlertTopicUpdate update) {
        stompDelegate.publishAlert(update);
        runAfterCommit(() -> {
            sendJsonBestEffort(alertsTopic, String.valueOf(update.lotId()), update);
            if (snsAlertNotifier != null) {
                SnsAlertNotifier notifier = snsAlertNotifier.getIfAvailable();
                if (notifier != null) {
                    notifier.notifyIfEligible(update);
                }
            }
        });
    }

    @Override
    public void publishReplayTick(ReplayTickUpdate update) {
        stompDelegate.publishReplayTick(update);
        runAfterCommit(() -> sendJsonBestEffort(replayTopic, String.valueOf(update.runId()), update));
    }

    /**
     * Publishes a vision batch job export event to {@code vision.jobs.requested}.
     */
    public void publishVisionJobRequested(String jobKey, String s3Key, long jobId, long lotId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobKey", jobKey);
        payload.put("jobId", jobId);
        payload.put("lotId", lotId);
        payload.put("s3Key", s3Key);
        payload.put("requestedAt", Instant.now());
        sendJsonBestEffort(visionJobsRequestedTopic, jobKey, payload);
    }

    /**
     * Publishes a vision batch job completion event to {@code vision.jobs.completed}.
     */
    public void publishVisionJobCompleted(String jobKey, String status, String resultsKey, Long jobId, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobKey", jobKey);
        payload.put("jobId", jobId);
        payload.put("status", status);
        payload.put("resultsKey", resultsKey);
        payload.put("message", message);
        payload.put("completedAt", Instant.now());
        sendJsonBestEffort(visionJobsCompletedTopic, jobKey, payload);
    }

    private String routeDomainEventTopic(ParkingEvent event) {
        return switch (event) {
            case ParkingEvent.VehicleEntered ignored -> gateEventsTopic;
            case ParkingEvent.VehicleExited ignored -> gateEventsTopic;
            case ParkingEvent.SlotChanged ignored -> slotUpdatesTopic;
            case ParkingEvent.WrongSlotRemapped ignored -> slotUpdatesTopic;
            case ParkingEvent.BookingConfirmed ignored -> slotUpdatesTopic;
            case ParkingEvent.AlertRaised ignored -> alertsTopic;
            case ParkingEvent.AlertAcknowledged ignored -> alertsTopic;
        };
    }

    private void sendJsonBestEffort(String topic, String key, Object payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            kafkaTemplate.send(topic, key, json).whenComplete((result, ex) -> {
                if (ex != null) {
                    log.warn("Kafka publish failed for topic={} key={}: {}", topic, key, ex.getMessage());
                }
            });
        } catch (RuntimeException ex) {
            log.warn("Kafka serialization/send error for topic={} key={}: {}", topic, key, ex.getMessage());
        }
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
