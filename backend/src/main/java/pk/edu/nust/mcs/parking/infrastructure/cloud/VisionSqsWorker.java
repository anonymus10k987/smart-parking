package pk.edu.nust.mcs.parking.infrastructure.cloud;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import pk.edu.nust.mcs.parking.application.vision.VisionImportService;
import pk.edu.nust.mcs.parking.infrastructure.persistence.VisionJobEntity;
import pk.edu.nust.mcs.parking.infrastructure.persistence.VisionJobEntity.Status;
import pk.edu.nust.mcs.parking.infrastructure.persistence.VisionJobRepository;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Scheduled SQS worker polling the {@code vision-results} queue. For each completed Lambda
 * vision job message it downloads {@code results_<key>.zip} from S3 and invokes
 * {@link VisionImportService} to validate and commit results atomically.
 */
@Service
@ConditionalOnProperty(name = "parking.aws.sqs.enabled", havingValue = "true")
public class VisionSqsWorker {

    private static final Logger log = LoggerFactory.getLogger(VisionSqsWorker.class);
    private static final int MAX_FAILURE_LEN = 500;

    private final SqsClient sqsClient;
    private final S3MediaSyncService s3MediaSyncService;
    private final VisionJobRepository jobRepository;
    private final VisionImportService visionImportService;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<KafkaEventPublisher> kafkaEventPublisher;
    private final String resultsQueueUrl;
    private final int waitTimeSeconds;

    public VisionSqsWorker(
            SqsClient sqsClient,
            S3MediaSyncService s3MediaSyncService,
            VisionJobRepository jobRepository,
            VisionImportService visionImportService,
            ObjectMapper objectMapper,
            ObjectProvider<KafkaEventPublisher> kafkaEventPublisher,
            @Value("${parking.aws.sqs.results-queue-url:${SQS_RESULTS_URL:}}") String resultsQueueUrl,
            @Value("${parking.aws.sqs.wait-time-seconds:5}") int waitTimeSeconds) {
        this.sqsClient = sqsClient;
        this.s3MediaSyncService = s3MediaSyncService;
        this.jobRepository = jobRepository;
        this.visionImportService = visionImportService;
        this.objectMapper = objectMapper;
        this.kafkaEventPublisher = kafkaEventPublisher;
        this.resultsQueueUrl = resultsQueueUrl != null ? resultsQueueUrl.trim() : "";
        this.waitTimeSeconds = Math.max(0, Math.min(20, waitTimeSeconds));
    }

    @Scheduled(fixedDelayString = "${parking.aws.sqs.poll-delay-ms:10000}")
    public int pollResultsOnce() {
        if (resultsQueueUrl.isBlank()) {
            log.warn("SQS polling enabled but parking.aws.sqs.results-queue-url (SQS_RESULTS_URL) is blank");
            return 0;
        }
        List<Message> messages;
        try {
            messages = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                    .queueUrl(resultsQueueUrl)
                    .maxNumberOfMessages(5)
                    .waitTimeSeconds(waitTimeSeconds)
                    .build()).messages();
        } catch (RuntimeException ex) {
            log.warn("SQS receiveMessage failed for queue={}: {}", resultsQueueUrl, ex.getMessage());
            return 0;
        }

        int processed = 0;
        for (Message message : messages) {
            if (processMessage(message)) {
                deleteMessageBestEffort(message);
                processed++;
            }
        }
        return processed;
    }

    /**
     * Processes a single completion message. Returns {@code true} when the message should be
     * deleted from SQS, or {@code false} when it should remain for retry / DLQ handling.
     */
    boolean processMessage(Message message) {
        JsonNode root;
        try {
            root = objectMapper.readTree(message.body());
        } catch (RuntimeException ex) {
            log.warn("Dropping malformed SQS vision result messageId={}: {}", message.messageId(), ex.getMessage());
            return true;
        }

        String jobKey = firstNonBlank(root, "job_key", "jobKey");
        if (jobKey.isBlank()) {
            log.warn("Dropping SQS vision result without job_key messageId={}", message.messageId());
            return true;
        }

        Optional<VisionJobEntity> jobOpt = jobRepository.findByJobKey(jobKey);
        if (jobOpt.isEmpty()) {
            log.warn("Unknown vision jobKey={} in SQS messageId={}; dropping message", jobKey, message.messageId());
            return true;
        }
        VisionJobEntity job = jobOpt.get();
        String status = firstNonBlank(root, "status").toUpperCase(Locale.ROOT);
        String resultsKey = firstNonBlank(root, "results_key", "resultsKey", "s3_key", "s3Key");
        if (resultsKey.isBlank()) {
            resultsKey = s3MediaSyncService.resultsPackageKey(jobKey);
        }

        if ("FAILED".equals(status) || "ERROR".equals(status)) {
            String error = firstNonBlank(root, "error", "message");
            markJobFailedIfNotReady(job, error.isBlank() ? "Remote Lambda vision job failed" : error);
            publishKafkaCompletion(jobKey, "FAILED", resultsKey, job.getId(), error);
            return true;
        }

        Path tempZip = null;
        try {
            tempZip = Files.createTempFile("vision-results-" + jobKey + "-", ".zip");
            long sizeBytes = s3MediaSyncService.downloadObject(resultsKey, tempZip);
            try (InputStream in = Files.newInputStream(tempZip)) {
                VisionImportService.ImportResult result = visionImportService.importResults(job.getId(), in, sizeBytes);
                log.info("Imported vision results from S3 for jobKey={} status={} idempotent={} sha256={}",
                        jobKey, result.status(), result.idempotent(), result.resultsSha256());
                publishKafkaCompletion(jobKey, result.status().name(), resultsKey, job.getId(),
                        result.idempotent() ? "idempotent" : "imported");
                return true;
            }
        } catch (IOException | RuntimeException ex) {
            log.warn("Failed importing SQS vision result jobKey={} s3Key={} messageId={}: {}",
                    jobKey, resultsKey, message.messageId(), ex.getMessage());
            return false;
        } finally {
            if (tempZip != null) {
                try {
                    Files.deleteIfExists(tempZip);
                } catch (IOException ignored) {
                    // best effort temp cleanup
                }
            }
        }
    }

    private void markJobFailedIfNotReady(VisionJobEntity job, String reason) {
        if (job.getStatus() == Status.READY) {
            return;
        }
        String safe = reason.length() <= MAX_FAILURE_LEN ? reason : reason.substring(0, MAX_FAILURE_LEN);
        job.setStatus(Status.FAILED);
        job.setFailureReason(safe);
        jobRepository.save(job);
    }

    private void publishKafkaCompletion(String jobKey, String status, String resultsKey, Long jobId, String message) {
        if (kafkaEventPublisher != null) {
            KafkaEventPublisher publisher = kafkaEventPublisher.getIfAvailable();
            if (publisher != null) {
                publisher.publishVisionJobCompleted(jobKey, status, resultsKey, jobId, message);
            }
        }
    }

    private void deleteMessageBestEffort(Message message) {
        try {
            sqsClient.deleteMessage(DeleteMessageRequest.builder()
                    .queueUrl(resultsQueueUrl)
                    .receiptHandle(message.receiptHandle())
                    .build());
        } catch (RuntimeException ex) {
            log.warn("Failed to delete SQS messageId={}: {}", message.messageId(), ex.getMessage());
        }
    }

    private static String firstNonBlank(JsonNode node, String... fields) {
        if (node == null) {
            return "";
        }
        for (String field : fields) {
            JsonNode candidate = node.get(field);
            if (candidate != null && !candidate.isNull()) {
                String value = candidate.asString("").trim();
                if (!value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }
}
