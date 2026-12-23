package pk.edu.nust.mcs.parking.infrastructure.cloud;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/**
 * Syncs vision clips, {@code job_<key>.zip}, and {@code results_<key>.zip} archives to Amazon S3
 * and generates time-limited presigned GET URLs when {@code parking.aws.s3.enabled=true}.
 */
@Service
@ConditionalOnProperty(name = "parking.aws.s3.enabled", havingValue = "true")
public class S3MediaSyncService {

    private final S3Client s3Client;
    private final S3Presigner s3Presigner;
    private final String bucket;
    private final Duration defaultPresignTtl;

    public S3MediaSyncService(
            S3Client s3Client,
            S3Presigner s3Presigner,
            @Value("${parking.aws.s3.bucket:${MEDIA_BUCKET:}}") String bucket,
            @Value("${parking.aws.s3.presign-ttl-minutes:15}") long presignTtlMinutes) {
        this.s3Client = s3Client;
        this.s3Presigner = s3Presigner;
        this.bucket = bucket != null ? bucket.trim() : "";
        this.defaultPresignTtl = Duration.ofMinutes(Math.max(1L, presignTtlMinutes));
    }

    public String bucketName() {
        return bucket;
    }

    public String clipKey(String jobKey, String relativeMediaPath) {
        requireSafeKeyPart(jobKey, "jobKey");
        requireSafeKeyPart(relativeMediaPath, "relativeMediaPath");
        return "media/" + jobKey + "/" + stripLeadingSlash(relativeMediaPath);
    }

    public String jobPackageKey(String jobKey) {
        requireSafeKeyPart(jobKey, "jobKey");
        return "jobs/job_" + jobKey + ".zip";
    }

    public String resultsPackageKey(String jobKey) {
        requireSafeKeyPart(jobKey, "jobKey");
        return "results/" + jobKey + "/results_" + jobKey + ".zip";
    }

    /**
     * Uploads a local clip file to S3 and returns the resulting object key.
     */
    public String uploadClip(String jobKey, String relativeMediaPath, Path localFile, String contentType) {
        requireConfiguredBucket();
        if (localFile == null || !Files.isRegularFile(localFile)) {
            throw new IllegalArgumentException("Clip file must exist: " + localFile);
        }
        String key = clipKey(jobKey, relativeMediaPath);
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(contentType != null && !contentType.isBlank() ? contentType : "application/octet-stream")
                .build();
        s3Client.putObject(request, RequestBody.fromFile(localFile));
        return key;
    }

    /**
     * Uploads {@code job_<key>.zip} to {@code jobs/job_<key>.zip} (matching the S3 -> SQS Lambda trigger).
     */
    public String uploadJobPackage(String jobKey, byte[] zipBytes) {
        return uploadZip(jobPackageKey(jobKey), zipBytes);
    }

    /**
     * Uploads {@code results_<key>.zip} to {@code results/<key>/results_<key>.zip}.
     */
    public String uploadResultsPackage(String jobKey, byte[] zipBytes) {
        return uploadZip(resultsPackageKey(jobKey), zipBytes);
    }

    /**
     * Downloads an S3 object to {@code targetFile}, overwriting any existing content safely.
     */
    public long downloadObject(String s3Key, Path targetFile) throws IOException {
        requireConfiguredBucket();
        requireSafeKeyPart(s3Key, "s3Key");
        if (targetFile == null) {
            throw new IllegalArgumentException("targetFile must not be null");
        }
        if (targetFile.getParent() != null) {
            Files.createDirectories(targetFile.getParent());
        }
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(bucket)
                .key(stripLeadingSlash(s3Key))
                .build();
        try (ResponseInputStream<GetObjectResponse> in = s3Client.getObject(request);
             OutputStream out = Files.newOutputStream(targetFile)) {
            return in.transferTo(out);
        }
    }

    /**
     * Generates a presigned GET URL using the configured default TTL.
     */
    public String presignGetUrl(String s3Key) {
        return presignGetUrl(s3Key, defaultPresignTtl);
    }

    /**
     * Generates a presigned GET URL valid for {@code ttl}.
     */
    public String presignGetUrl(String s3Key, Duration ttl) {
        requireConfiguredBucket();
        requireSafeKeyPart(s3Key, "s3Key");
        Duration effectiveTtl = (ttl == null || ttl.isNegative() || ttl.isZero()) ? defaultPresignTtl : ttl;
        GetObjectRequest getRequest = GetObjectRequest.builder()
                .bucket(bucket)
                .key(stripLeadingSlash(s3Key))
                .build();
        GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(effectiveTtl)
                .getObjectRequest(getRequest)
                .build();
        return s3Presigner.presignGetObject(presignRequest).url().toString();
    }

    private String uploadZip(String key, byte[] zipBytes) {
        requireConfiguredBucket();
        if (zipBytes == null || zipBytes.length == 0) {
            throw new IllegalArgumentException("ZIP payload must not be empty");
        }
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType("application/zip")
                .build();
        s3Client.putObject(request, RequestBody.fromBytes(zipBytes));
        return key;
    }

    private void requireConfiguredBucket() {
        if (bucket.isBlank()) {
            throw new IllegalStateException("parking.aws.s3.bucket (MEDIA_BUCKET) must be configured when S3 is enabled");
        }
    }

    private static void requireSafeKeyPart(String value, String name) {
        if (value == null || value.isBlank() || value.contains("..") || value.contains("\\")) {
            throw new IllegalArgumentException("Invalid S3 " + name);
        }
    }

    private static String stripLeadingSlash(String path) {
        String clean = path.trim();
        while (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        return clean;
    }
}
