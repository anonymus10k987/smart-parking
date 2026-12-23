package pk.edu.nust.mcs.parking.infrastructure.cloud;

import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import pk.edu.nust.mcs.parking.application.port.EventPublisher.AlertTopicUpdate;
import pk.edu.nust.mcs.parking.domain.alert.AlertSeverity;
import pk.edu.nust.mcs.parking.domain.alert.AlertType;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;

/**
 * Publishes critical parking alerts ({@code HIGH}-severity alerts, {@code FLAGGED_PLATE},
 * {@code LOT_FULL}, and {@code ASK_GUARD} escalations) to Amazon SNS when
 * {@code parking.aws.sns.enabled=true}.
 */
@Service
@ConditionalOnProperty(name = "parking.aws.sns.enabled", havingValue = "true")
public class SnsAlertNotifier {

    private static final Logger log = LoggerFactory.getLogger(SnsAlertNotifier.class);

    private final SnsClient snsClient;
    private final String topicArn;

    public SnsAlertNotifier(
            SnsClient snsClient,
            @Value("${parking.aws.sns.alerts-topic-arn:${SNS_ALERTS_TOPIC_ARN:}}") String topicArn) {
        this.snsClient = snsClient;
        this.topicArn = topicArn != null ? topicArn.trim() : "";
    }

    /**
     * Evaluates whether an alert update warrants SNS escalation.
     * Acknowledged alerts are always suppressed.
     */
    public boolean isEligible(AlertTopicUpdate update) {
        if (update == null || update.acknowledgedAt() != null) {
            return false;
        }
        if (update.severity() == AlertSeverity.HIGH) {
            return true;
        }
        if (update.type() == AlertType.FLAGGED_PLATE || update.type() == AlertType.LOT_FULL) {
            return true;
        }
        if (update.message() != null) {
            String upper = update.message().toUpperCase(Locale.ROOT);
            return upper.contains("ASK_GUARD") || upper.contains("GUARD DECISION REQUIRED");
        }
        return false;
    }

    /**
     * Publishes the alert to SNS if eligible and a topic ARN is configured.
     * Failures are logged and never interrupt parking operations.
     */
    public boolean notifyIfEligible(AlertTopicUpdate update) {
        if (!isEligible(update)) {
            return false;
        }
        if (topicArn.isBlank()) {
            log.warn("SNS alerts enabled but parking.aws.sns.alerts-topic-arn is blank; skipping alert id={}",
                    update.id());
            return false;
        }
        String subject = truncate("[SmartParking] " + update.type() + " - " + update.severity(), 100);
        String body = formatMessage(update);
        try {
            PublishRequest request = PublishRequest.builder()
                    .topicArn(topicArn)
                    .subject(subject)
                    .message(body)
                    .messageAttributes(Map.of(
                            "alertType", stringAttr(update.type().name()),
                            "severity", stringAttr(update.severity().name()),
                            "lotId", stringAttr(String.valueOf(update.lotId()))
                    ))
                    .build();
            snsClient.publish(request);
            return true;
        } catch (RuntimeException ex) {
            log.warn("SNS publish failed for alert id={} type={}: {}", update.id(), update.type(), ex.getMessage());
            return false;
        }
    }

    private static String formatMessage(AlertTopicUpdate update) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("Alert #").append(update.id())
                .append(" [").append(update.severity()).append("] ")
                .append(update.type()).append('\n')
                .append("Lot: ").append(update.lotName()).append(" (#").append(update.lotId()).append(")\n")
                .append("Message: ").append(update.message()).append('\n');
        if (update.sessionId() != null) {
            sb.append("Session ID: ").append(update.sessionId()).append('\n');
        }
        if (update.eventId() != null) {
            sb.append("Decision Event ID: ").append(update.eventId()).append('\n');
        }
        sb.append("Created At: ").append(update.createdAt());
        return sb.toString();
    }

    private static MessageAttributeValue stringAttr(String value) {
        return MessageAttributeValue.builder()
                .dataType("String")
                .stringValue(value)
                .build();
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
