package pk.edu.nust.mcs.parking.infrastructure.cloud;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import pk.edu.nust.mcs.parking.application.port.EventPublisher;
import pk.edu.nust.mcs.parking.infrastructure.messaging.StompEventPublisher;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.ssm.SsmClient;

@SpringBootTest
class CloudAdaptersDisabledByDefaultTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private EventPublisher eventPublisher;

    @Test
    void noCloudAdaptersOrAwsClientsLoadWhenFeatureFlagsAreFalse() {
        assertThat(eventPublisher).isInstanceOf(StompEventPublisher.class);
        assertThat(context.getBeansOfType(KafkaEventPublisher.class)).isEmpty();
        assertThat(context.getBeansOfType(S3MediaSyncService.class)).isEmpty();
        assertThat(context.getBeansOfType(SnsAlertNotifier.class)).isEmpty();
        assertThat(context.getBeansOfType(DynamoDecisionMirror.class)).isEmpty();
        assertThat(context.getBeansOfType(VisionSqsWorker.class)).isEmpty();
        assertThat(context.getBeansOfType(S3Client.class)).isEmpty();
        assertThat(context.getBeansOfType(SqsClient.class)).isEmpty();
        assertThat(context.getBeansOfType(SnsClient.class)).isEmpty();
        assertThat(context.getBeansOfType(DynamoDbClient.class)).isEmpty();
        assertThat(context.getBeansOfType(SsmClient.class)).isEmpty();
    }
}
