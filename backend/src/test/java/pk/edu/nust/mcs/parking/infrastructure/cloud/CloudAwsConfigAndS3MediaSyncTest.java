package pk.edu.nust.mcs.parking.infrastructure.cloud;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;

class CloudAwsConfigAndS3MediaSyncTest {

    @Test
    void resolveRegionDefaultsToApSoutheast2() {
        assertThat(CloudAwsConfig.resolveRegion(null)).isEqualTo(Region.AP_SOUTHEAST_2);
        assertThat(CloudAwsConfig.resolveRegion("   ")).isEqualTo(Region.AP_SOUTHEAST_2);
        assertThat(CloudAwsConfig.resolveRegion(" us-east-1 ")).isEqualTo(Region.US_EAST_1);
    }

    @Test
    void uploadsClipsZipsDownloadsAndPresignsWithCanonicalKeys(@TempDir Path tempDir) throws Exception {
        S3Client s3Client = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().eTag("etag-1").build());

        byte[] payload = "zip-content".getBytes(StandardCharsets.UTF_8);
        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(
                new ResponseInputStream<>(
                        GetObjectResponse.builder().contentLength((long) payload.length).build(),
                        AbortableInputStream.create(new ByteArrayInputStream(payload))
                ));

        PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
        when(presigned.url()).thenReturn(URI.create("https://example-bucket.s3.ap-southeast-2.amazonaws.com/test?sig=1").toURL());
        when(presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(presigned);

        S3MediaSyncService service = new S3MediaSyncService(s3Client, presigner, "smart-parking-media", 15);

        Path clipFile = tempDir.resolve("entry.mp4");
        Files.writeString(clipFile, "mp4-bytes");

        assertThat(service.uploadClip("webdemo", "clips/entry.mp4", clipFile, "video/mp4"))
                .isEqualTo("media/webdemo/clips/entry.mp4");
        assertThat(service.uploadJobPackage("webdemo", payload))
                .isEqualTo("jobs/job_webdemo.zip");
        assertThat(service.uploadResultsPackage("webdemo", payload))
                .isEqualTo("results/webdemo/results_webdemo.zip");

        ArgumentCaptor<PutObjectRequest> putCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client, org.mockito.Mockito.times(3)).putObject(putCaptor.capture(), any(RequestBody.class));
        assertThat(putCaptor.getAllValues())
                .extracting(PutObjectRequest::bucket, PutObjectRequest::key, PutObjectRequest::contentType)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("smart-parking-media", "media/webdemo/clips/entry.mp4", "video/mp4"),
                        org.assertj.core.groups.Tuple.tuple("smart-parking-media", "jobs/job_webdemo.zip", "application/zip"),
                        org.assertj.core.groups.Tuple.tuple("smart-parking-media", "results/webdemo/results_webdemo.zip", "application/zip")
                );

        Path downloadTarget = tempDir.resolve("downloaded/results.zip");
        long bytes = service.downloadObject("results/webdemo/results_webdemo.zip", downloadTarget);
        assertThat(bytes).isEqualTo(payload.length);
        assertThat(Files.readAllBytes(downloadTarget)).isEqualTo(payload);

        String url = service.presignGetUrl("results/webdemo/results_webdemo.zip", Duration.ofMinutes(5));
        assertThat(url).contains("https://example-bucket.s3.ap-southeast-2.amazonaws.com");

        assertThatThrownBy(() -> service.clipKey("bad/../key", "clips/a.mp4"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
