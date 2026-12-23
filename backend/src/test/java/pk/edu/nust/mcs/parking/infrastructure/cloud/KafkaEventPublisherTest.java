package pk.edu.nust.mcs.parking.infrastructure.cloud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import pk.edu.nust.mcs.parking.application.port.EventPublisher.AlertTopicUpdate;
import pk.edu.nust.mcs.parking.application.port.EventPublisher.GateDisplayUpdate;
import pk.edu.nust.mcs.parking.application.port.EventPublisher.ReplayTickUpdate;
import pk.edu.nust.mcs.parking.application.port.EventPublisher.SlotTopicUpdate;
import pk.edu.nust.mcs.parking.domain.alert.AlertSeverity;
import pk.edu.nust.mcs.parking.domain.alert.AlertType;
import pk.edu.nust.mcs.parking.domain.event.ParkingEvent;
import pk.edu.nust.mcs.parking.domain.money.Money;
import pk.edu.nust.mcs.parking.domain.plate.PlateNumber;
import pk.edu.nust.mcs.parking.domain.slot.SlotStatus;
import pk.edu.nust.mcs.parking.infrastructure.messaging.StompEventPublisher;
import tools.jackson.databind.ObjectMapper;

class KafkaEventPublisherTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    private StompEventPublisher stompDelegate;
    private KafkaTemplate<String, String> kafkaTemplate;
    private SnsAlertNotifier snsNotifier;
    private KafkaEventPublisher publisher;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        stompDelegate = mock(StompEventPublisher.class);
        kafkaTemplate = mock(KafkaTemplate.class);
        snsNotifier = mock(SnsAlertNotifier.class);
        ObjectProvider<SnsAlertNotifier> snsProvider = mock(ObjectProvider.class);
        when(snsProvider.getIfAvailable()).thenReturn(snsNotifier);
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        publisher = new KafkaEventPublisher(
                stompDelegate,
                kafkaTemplate,
                new ObjectMapper(),
                snsProvider,
                "parking.gate-events",
                "parking.slot-updates",
                "parking.alerts",
                "parking.replay",
                "vision.jobs.requested",
                "vision.jobs.completed"
        );
    }

    @Test
    void delegatesToStompAndRoutesEveryEventTypeToExpectedKafkaTopic() {
        ParkingEvent.VehicleEntered entered =
                new ParkingEvent.VehicleEntered(1L, 10L, PlateNumber.of("LEA-1234"), 5L, NOW);
        ParkingEvent.VehicleExited exited =
                new ParkingEvent.VehicleExited(1L, 10L, PlateNumber.of("LEA-1234"), Money.ofPaisa(5000), NOW);
        ParkingEvent.SlotChanged slotChanged =
                new ParkingEvent.SlotChanged(1L, 5L, SlotStatus.OCCUPIED, 10L, NOW);
        SlotTopicUpdate slotUpdate = new SlotTopicUpdate(1L, 39, 0, 1, 0, NOW, List.of());
        GateDisplayUpdate gateUpdate = new GateDisplayUpdate(
                "gate-1", 1L, "OPEN", "S1-01", "S1", 1, "L**-1234", "TK1", 0L, "Welcome", NOW, 99L);
        AlertTopicUpdate alertUpdate = new AlertTopicUpdate(
                7L, 1L, "Saddar", AlertType.FLAGGED_PLATE, AlertSeverity.HIGH, "Watchlist hit", 10L, NOW, null, 99L);
        ReplayTickUpdate replayTick = new ReplayTickUpdate(
                3L, 2L, "entry_01", "ENTRY", 1000L, 5000L, 1.0, "RUNNING", NOW);

        publisher.publish(entered);
        publisher.publish(exited);
        publisher.publish(slotChanged);
        publisher.publishSlotUpdate(slotUpdate);
        publisher.publishGateDisplay(gateUpdate);
        publisher.publishAlert(alertUpdate);
        publisher.publishReplayTick(replayTick);
        publisher.publishVisionJobRequested("webdemo", "jobs/job_webdemo.zip", 1L, 1L);
        publisher.publishVisionJobCompleted("webdemo", "READY", "results/webdemo/results_webdemo.zip", 1L, "imported");

        verify(stompDelegate).publish(entered);
        verify(stompDelegate).publish(exited);
        verify(stompDelegate).publish(slotChanged);
        verify(stompDelegate).publishSlotUpdate(slotUpdate);
        verify(stompDelegate).publishGateDisplay(gateUpdate);
        verify(stompDelegate).publishAlert(alertUpdate);
        verify(stompDelegate).publishReplayTick(replayTick);

        verify(kafkaTemplate).send(eq("parking.gate-events"), eq("gate-1"), anyString());
        verify(kafkaTemplate).send(eq("parking.slot-updates"), eq("1"), org.mockito.ArgumentMatchers.contains("39"));
        verify(kafkaTemplate).send(eq("parking.alerts"), eq("1"), org.mockito.ArgumentMatchers.contains("FLAGGED_PLATE"));
        verify(kafkaTemplate).send(eq("parking.replay"), eq("3"), org.mockito.ArgumentMatchers.contains("entry_01"));
        verify(kafkaTemplate).send(eq("vision.jobs.requested"), eq("webdemo"), org.mockito.ArgumentMatchers.contains("jobs/job_webdemo.zip"));
        verify(kafkaTemplate).send(eq("vision.jobs.completed"), eq("webdemo"), org.mockito.ArgumentMatchers.contains("READY"));
        verify(snsNotifier).notifyIfEligible(alertUpdate);
    }

    @Test
    void publishesToKafkaAndSnsOnlyAfterTransactionCommit() {
        AlertTopicUpdate alertUpdate = new AlertTopicUpdate(
                8L, 1L, "Saddar", AlertType.LOT_FULL, AlertSeverity.MEDIUM, "Lot full", null, NOW, null, null);

        TransactionSynchronizationManager.initSynchronization();
        try {
            publisher.publishAlert(alertUpdate);
            verify(kafkaTemplate, never()).send(anyString(), anyString(), anyString());
            verify(snsNotifier, never()).notifyIfEligible(any());

            List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
            assertThat(syncs).hasSize(1);
            syncs.forEach(TransactionSynchronization::afterCommit);

            verify(kafkaTemplate).send(eq("parking.alerts"), eq("1"), anyString());
            verify(snsNotifier).notifyIfEligible(alertUpdate);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void swallowsKafkaBrokerFailuresWithoutBreakingCallers() {
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("broker unreachable"));

        SlotTopicUpdate slotUpdate = new SlotTopicUpdate(1L, 40, 0, 0, 0, NOW, List.of());
        assertThatCode(() -> publisher.publishSlotUpdate(slotUpdate)).doesNotThrowAnyException();
        verify(stompDelegate).publishSlotUpdate(slotUpdate);
    }
}
