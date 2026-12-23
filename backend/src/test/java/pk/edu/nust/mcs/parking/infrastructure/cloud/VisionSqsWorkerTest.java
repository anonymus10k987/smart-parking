package pk.edu.nust.mcs.parking.infrastructure.cloud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import pk.edu.nust.mcs.parking.application.vision.VisionImportService;
import pk.edu.nust.mcs.parking.infrastructure.persistence.VisionJobEntity;
import pk.edu.nust.mcs.parking.infrastructure.persistence.VisionJobEntity.Status;
import pk.edu.nust.mcs.parking.infrastructure.persistence.VisionJobRepository;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;
import tools.jackson.databind.ObjectMapper;

class VisionSqsWorkerTest {

    private static final String QUEUE_URL = "https://sqs.ap-southeast-2.amazonaws.com/123456789012/vision-results";

    private SqsClient sqsClient;
    private S3MediaSyncService s3MediaSyncService;
    private VisionJobRepository jobRepository;
    private VisionImportService visionImportService;
    private KafkaEventPublisher kafkaPublisher;
    private VisionSqsWorker worker;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        sqsClient = mock(SqsClient.class);
        s3MediaSyncService = mock(S3MediaSyncService.class);
        jobRepository = mock(VisionJobRepository.class);
        visionImportService = mock(VisionImportService.class);
        kafkaPublisher = mock(KafkaEventPublisher.class);
        ObjectProvider<KafkaEventPublisher> kafkaProvider = mock(ObjectProvider.class);
        when(kafkaProvider.getIfAvailable()).thenReturn(kafkaPublisher);

        worker = new VisionSqsWorker(
                sqsClient,
                s3MediaSyncService,
                jobRepository,
                visionImportService,
                new ObjectMapper(),
                kafkaProvider,
                QUEUE_URL,
                1
        );
    }

    @Test
    void downloadsResultsFromS3ImportsAndDeletesSqsMessage() throws Exception {
        VisionJobEntity job = new VisionJobEntity("webdemo", 1L, Status.EXPORTED, 1L, Instant.now());
        ReflectionTestUtils.setField(job, "id", 42L);
        when(jobRepository.findByJobKey("webdemo")).thenReturn(Optional.of(job));

        Message message = Message.builder()
                .messageId("m-1")
                .receiptHandle("rh-1")
                .body("{\"job_key\":\"webdemo\",\"results_key\":\"results/webdemo/results_webdemo.zip\",\"status\":\"COMPLETED\"}")
                .build();
        when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class)))
                .thenReturn(ReceiveMessageResponse.builder().messages(message).build());

        doAnswer(inv -> {
            Path target = inv.getArgument(1);
            Files.writeString(target, "fake-zip");
            return 8L;
        }).when(s3MediaSyncService).downloadObject(eq("results/webdemo/results_webdemo.zip"), any(Path.class));

        when(visionImportService.importResults(eq(42L), any(InputStream.class), eq(8L)))
                .thenReturn(new VisionImportService.ImportResult(
                        42L, "webdemo", Status.READY, false, "abc123",
                        new VisionImportService.ImportCounts(5, 2, 10), Map.of()));

        int processed = worker.pollResultsOnce();

        assertThat(processed).isEqualTo(1);
        verify(visionImportService).importResults(eq(42L), any(InputStream.class), eq(8L));
        verify(sqsClient).deleteMessage(any(DeleteMessageRequest.class));
        verify(kafkaPublisher).publishVisionJobCompleted(
                "webdemo", "READY", "results/webdemo/results_webdemo.zip", 42L, "imported");
    }

    @Test
    void keepsMessageInQueueWhenS3DownloadFailsTransiently() throws Exception {
        VisionJobEntity job = new VisionJobEntity("webdemo", 1L, Status.EXPORTED, 1L, Instant.now());
        ReflectionTestUtils.setField(job, "id", 42L);
        when(jobRepository.findByJobKey("webdemo")).thenReturn(Optional.of(job));
        when(s3MediaSyncService.resultsPackageKey("webdemo"))
                .thenReturn("results/webdemo/results_webdemo.zip");
        doThrow(new IOException("network timeout"))
                .when(s3MediaSyncService).downloadObject(any(), any());

        Message message = Message.builder()
                .messageId("m-2")
                .receiptHandle("rh-2")
                .body("{\"job_key\":\"webdemo\",\"status\":\"COMPLETED\"}")
                .build();
        when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class)))
                .thenReturn(ReceiveMessageResponse.builder().messages(message).build());

        int processed = worker.pollResultsOnce();

        assertThat(processed).isEqualTo(0);
        verify(sqsClient, never()).deleteMessage(any(DeleteMessageRequest.class));
        verify(visionImportService, never()).importResults(anyLong(), any(), anyLong());
    }

    @Test
    void marksNonReadyJobFailedOnErrorStatusAndDeletesMessage() {
        VisionJobEntity job = new VisionJobEntity("webdemo", 1L, Status.EXPORTED, 1L, Instant.now());
        ReflectionTestUtils.setField(job, "id", 42L);
        when(jobRepository.findByJobKey("webdemo")).thenReturn(Optional.of(job));
        when(s3MediaSyncService.resultsPackageKey("webdemo"))
                .thenReturn("results/webdemo/results_webdemo.zip");

        Message message = Message.builder()
                .messageId("m-3")
                .receiptHandle("rh-3")
                .body("{\"job_key\":\"webdemo\",\"status\":\"FAILED\",\"error\":\"ffmpeg crashed\"}")
                .build();
        when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class)))
                .thenReturn(ReceiveMessageResponse.builder().messages(message).build());

        int processed = worker.pollResultsOnce();

        assertThat(processed).isEqualTo(1);
        assertThat(job.getStatus()).isEqualTo(Status.FAILED);
        assertThat(job.getFailureReason()).isEqualTo("ffmpeg crashed");
        verify(jobRepository).save(job);
        verify(sqsClient).deleteMessage(any(DeleteMessageRequest.class));
    }

    @Test
    void dropsMalformedMessagesSoTheyDoNotPoisonQueue() {
        Message message = Message.builder()
                .messageId("m-4")
                .receiptHandle("rh-4")
                .body("{not-json")
                .build();
        when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class)))
                .thenReturn(ReceiveMessageResponse.builder().messages(message).build());

        int processed = worker.pollResultsOnce();

        assertThat(processed).isEqualTo(1);
        verify(sqsClient).deleteMessage(any(DeleteMessageRequest.class));
    }
}
