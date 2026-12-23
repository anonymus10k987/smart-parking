package pk.edu.nust.mcs.parking.infrastructure.cloud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import pk.edu.nust.mcs.parking.application.port.EventPublisher.AlertTopicUpdate;
import pk.edu.nust.mcs.parking.domain.alert.AlertSeverity;
import pk.edu.nust.mcs.parking.domain.alert.AlertType;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;

class SnsAlertNotifierTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final String TOPIC_ARN = "arn:aws:sns:ap-southeast-2:123456789012:smart-parking-alerts";

    @Test
    void publishesFlaggedPlateLotFullAndAskGuardButSuppressesRoutineAndAcknowledgedAlerts() {
        SnsClient snsClient = mock(SnsClient.class);
        when(snsClient.publish(any(PublishRequest.class)))
                .thenReturn(PublishResponse.builder().messageId("msg-1").build());

        SnsAlertNotifier notifier = new SnsAlertNotifier(snsClient, TOPIC_ARN);

        AlertTopicUpdate flagged = new AlertTopicUpdate(
                1L, 1L, "Saddar", AlertType.FLAGGED_PLATE, AlertSeverity.HIGH, "Watchlist plate", 10L, NOW, null, 2L);
        AlertTopicUpdate lotFull = new AlertTopicUpdate(
                2L, 1L, "Saddar", AlertType.LOT_FULL, AlertSeverity.MEDIUM, "Lot full", null, NOW, null, null);
        AlertTopicUpdate askGuard = new AlertTopicUpdate(
                3L, 1L, "Saddar", AlertType.WRONG_SLOT, AlertSeverity.MEDIUM,
                "Guard decision required for S1-07: ASK_GUARD ambiguous Re-ID", null, NOW, null, 4L);
        AlertTopicUpdate overstay = new AlertTopicUpdate(
                4L, 1L, "Saddar", AlertType.OVERSTAY, AlertSeverity.MEDIUM, "Overstay 12h", 11L, NOW, null, null);
        AlertTopicUpdate acked = new AlertTopicUpdate(
                5L, 1L, "Saddar", AlertType.FLAGGED_PLATE, AlertSeverity.HIGH, "Already handled", 12L, NOW, NOW, null);

        assertThat(notifier.notifyIfEligible(flagged)).isTrue();
        assertThat(notifier.notifyIfEligible(lotFull)).isTrue();
        assertThat(notifier.notifyIfEligible(askGuard)).isTrue();
        assertThat(notifier.notifyIfEligible(overstay)).isFalse();
        assertThat(notifier.notifyIfEligible(acked)).isFalse();

        ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
        verify(snsClient, times(3)).publish(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(req -> {
            assertThat(req.topicArn()).isEqualTo(TOPIC_ARN);
            assertThat(req.messageAttributes()).containsKeys("alertType", "severity", "lotId");
        });
    }

    @Test
    void skipsWhenTopicArnIsBlankAndSwallowsClientErrors() {
        SnsClient snsClient = mock(SnsClient.class);
        AlertTopicUpdate flagged = new AlertTopicUpdate(
                1L, 1L, "Saddar", AlertType.FLAGGED_PLATE, AlertSeverity.HIGH, "Hit", 1L, NOW, null, null);

        SnsAlertNotifier unconfigured = new SnsAlertNotifier(snsClient, " ");
        assertThat(unconfigured.notifyIfEligible(flagged)).isFalse();
        verify(snsClient, never()).publish(any(PublishRequest.class));

        when(snsClient.publish(any(PublishRequest.class))).thenThrow(new RuntimeException("SNS down"));
        SnsAlertNotifier failing = new SnsAlertNotifier(snsClient, TOPIC_ARN);
        assertThat(failing.notifyIfEligible(flagged)).isFalse();
    }
}
