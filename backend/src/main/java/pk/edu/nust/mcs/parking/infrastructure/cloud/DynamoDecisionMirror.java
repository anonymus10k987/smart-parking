package pk.edu.nust.mcs.parking.infrastructure.cloud;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import pk.edu.nust.mcs.parking.infrastructure.persistence.DecisionEventEntity;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

/**
 * Asynchronous, best-effort mirror writing explainable {@link DecisionEventEntity} telemetry
 * into Amazon DynamoDB ({@code smart-parking-decision-events}) after database commit when
 * {@code parking.aws.dynamodb.enabled=true}.
 */
@Service
@ConditionalOnProperty(name = "parking.aws.dynamodb.enabled", havingValue = "true")
public class DynamoDecisionMirror implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DynamoDecisionMirror.class);
    private static final long TTL_SECONDS = Duration.ofDays(30).toSeconds();
    private static final int MAX_DETAILS_CHARS = 16_000;

    private final DynamoDbClient dynamoDbClient;
    private final String tableName;
    private final Executor executor;
    private final ExecutorService ownedExecutor;

    @Autowired
    public DynamoDecisionMirror(
            DynamoDbClient dynamoDbClient,
            @Value("${parking.aws.dynamodb.decision-table:${DYNAMODB_DECISION_TABLE:smart-parking-decision-events}}")
            String tableName) {
        this.dynamoDbClient = dynamoDbClient;
        this.tableName = tableName != null && !tableName.isBlank() ? tableName.trim() : "smart-parking-decision-events";
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                1,
                2,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(512),
                r -> {
                    Thread t = new Thread(r, "dynamo-decision-mirror");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy()
        );
        this.ownedExecutor = pool;
        this.executor = pool;
    }

    /**
     * Package-private constructor for deterministic unit tests.
     */
    DynamoDecisionMirror(DynamoDbClient dynamoDbClient, String tableName, Executor executor) {
        this.dynamoDbClient = dynamoDbClient;
        this.tableName = tableName;
        this.executor = executor;
        this.ownedExecutor = null;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onDecisionEventRecorded(DecisionEventEntity event) {
        mirrorAsync(event);
    }

    public void mirrorAsync(DecisionEventEntity event) {
        if (event == null) {
            return;
        }
        try {
            executor.execute(() -> writeItemBestEffort(event));
        } catch (RuntimeException ex) {
            log.warn("Failed to enqueue DynamoDB decision mirror for eventId={}: {}", event.getId(), ex.getMessage());
        }
    }

    void writeItemBestEffort(DecisionEventEntity event) {
        try {
            Instant occurredAt = event.getOccurredAt() != null ? event.getOccurredAt() : Instant.now();
            String eventId = event.getId() != null ? String.valueOf(event.getId()) : "unsaved-" + occurredAt.toEpochMilli();
            long lotId = event.getLotId() != null ? event.getLotId() : 0L;

            Map<String, AttributeValue> item = new LinkedHashMap<>();
            // Matches CloudFormation KeySchema (HASH: lotId [S], RANGE: eventTsId [S], TTL: ttlEpoch [N])
            item.put("lotId", s("LOT#" + lotId));
            item.put("eventTsId", s(occurredAt + "#" + eventId));
            item.put("eventId", s(eventId));
            item.put("lotIdNumeric", n(lotId));
            if (event.getSessionId() != null) {
                item.put("sessionId", n(event.getSessionId()));
            }
            item.put("eventType", s(nonNull(event.getEventType())));
            item.put("summary", s(nonNull(event.getSummary())));
            item.put("ruleApplied", s(nonNull(event.getRuleApplied())));
            if (event.getDetailsJson() != null && !event.getDetailsJson().isBlank()) {
                item.put("detailsJson", s(truncate(event.getDetailsJson(), MAX_DETAILS_CHARS)));
            }
            item.put("occurredAt", s(occurredAt.toString()));
            item.put("ttlEpoch", n(occurredAt.getEpochSecond() + TTL_SECONDS));

            dynamoDbClient.putItem(PutItemRequest.builder()
                    .tableName(tableName)
                    .item(item)
                    .build());
        } catch (RuntimeException ex) {
            log.warn("DynamoDB mirror failed for table={} eventId={}: {}", tableName, event.getId(), ex.getMessage());
        }
    }

    @Override
    public void destroy() {
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    private static AttributeValue s(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private static AttributeValue n(long value) {
        return AttributeValue.builder().n(String.valueOf(value)).build();
    }

    private static String nonNull(String value) {
        return value != null ? value : "";
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
