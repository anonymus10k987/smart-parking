package pk.edu.nust.mcs.parking.infrastructure.cloud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import pk.edu.nust.mcs.parking.infrastructure.persistence.DecisionEventEntity;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;

class DynamoDecisionMirrorTest {

    @Test
    void writesDecisionEventAttributesAndTtlToConfiguredTable() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.putItem(any(PutItemRequest.class)))
                .thenReturn(PutItemResponse.builder().build());

        DynamoDecisionMirror mirror = new DynamoDecisionMirror(
                client, "smart-parking-decision-events", Runnable::run);

        Instant occurredAt = Instant.parse("2026-12-23T12:00:00Z");
        DecisionEventEntity entity = new DecisionEventEntity(
                1L, 42L, "WRONG_SLOT_GUARD_REQUIRED", "Ambiguous match", "VehicleMatcher.Cosine",
                "{\"score\":0.71}", occurredAt
        );
        ReflectionTestUtils.setField(entity, "id", 101L);

        mirror.onDecisionEventRecorded(entity);

        ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
        verify(client).putItem(captor.capture());
        PutItemRequest req = captor.getValue();
        assertThat(req.tableName()).isEqualTo("smart-parking-decision-events");
        assertThat(req.item().get("lotId").s()).isEqualTo("LOT#1");
        assertThat(req.item().get("eventTsId").s()).isEqualTo(occurredAt + "#101");
        assertThat(req.item().get("eventId").s()).isEqualTo("101");
        assertThat(req.item().get("lotIdNumeric").n()).isEqualTo("1");
        assertThat(req.item().get("sessionId").n()).isEqualTo("42");
        assertThat(req.item().get("eventType").s()).isEqualTo("WRONG_SLOT_GUARD_REQUIRED");
        assertThat(req.item().get("detailsJson").s()).isEqualTo("{\"score\":0.71}");
        assertThat(Long.parseLong(req.item().get("ttlEpoch").n())).isGreaterThan(occurredAt.getEpochSecond());
    }

    @Test
    void swallowsDynamoDbFailuresWithoutThrowing() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.putItem(any(PutItemRequest.class))).thenThrow(new RuntimeException("throttled"));

        DynamoDecisionMirror mirror = new DynamoDecisionMirror(
                client, "smart-parking-decision-events", Runnable::run);
        DecisionEventEntity entity = new DecisionEventEntity(
                1L, null, "ENTRY", "Entered", "NearestSlot", "{}", Instant.now()
        );

        assertThatCode(() -> mirror.mirrorAsync(entity)).doesNotThrowAnyException();
    }
}
