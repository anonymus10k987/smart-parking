package pk.edu.nust.mcs.parking.infrastructure.cloud;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.ssm.SsmClient;

/**
 * AWS SDK v2 client configuration using {@link DefaultCredentialsProvider} (so EC2 IAM Instance
 * Profiles work with zero hardcoded credentials) and the lightweight {@link UrlConnectionHttpClient}.
 * Each service client is created only when its feature flag is enabled.
 */
@Configuration
public class CloudAwsConfig {

    public static final String DEFAULT_REGION = "ap-southeast-2";

    @Value("${parking.aws.region:${AWS_REGION:" + DEFAULT_REGION + "}}")
    private String configuredRegion;

    @Bean
    @ConditionalOnProperty(name = "parking.aws.s3.enabled", havingValue = "true")
    public S3Client s3Client() {
        return S3Client.builder()
                .region(resolveRegion(configuredRegion))
                .credentialsProvider(defaultCredentials())
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .overrideConfiguration(overrideConfig(Duration.ofSeconds(120), Duration.ofSeconds(60)))
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "parking.aws.s3.enabled", havingValue = "true")
    public S3Presigner s3Presigner() {
        return S3Presigner.builder()
                .region(resolveRegion(configuredRegion))
                .credentialsProvider(defaultCredentials())
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "parking.aws.sqs.enabled", havingValue = "true")
    public SqsClient sqsClient() {
        return SqsClient.builder()
                .region(resolveRegion(configuredRegion))
                .credentialsProvider(defaultCredentials())
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .overrideConfiguration(overrideConfig(Duration.ofSeconds(30), Duration.ofSeconds(20)))
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "parking.aws.sns.enabled", havingValue = "true")
    public SnsClient snsClient() {
        return SnsClient.builder()
                .region(resolveRegion(configuredRegion))
                .credentialsProvider(defaultCredentials())
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .overrideConfiguration(overrideConfig(Duration.ofSeconds(10), Duration.ofSeconds(5)))
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "parking.aws.dynamodb.enabled", havingValue = "true")
    public DynamoDbClient dynamoDbClient() {
        return DynamoDbClient.builder()
                .region(resolveRegion(configuredRegion))
                .credentialsProvider(defaultCredentials())
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .overrideConfiguration(overrideConfig(Duration.ofSeconds(10), Duration.ofSeconds(4)))
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "parking.aws.ssm.enabled", havingValue = "true")
    public SsmClient ssmClient() {
        return SsmClient.builder()
                .region(resolveRegion(configuredRegion))
                .credentialsProvider(defaultCredentials())
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .overrideConfiguration(overrideConfig(Duration.ofSeconds(10), Duration.ofSeconds(4)))
                .build();
    }

    static Region resolveRegion(String regionName) {
        String effective = (regionName == null || regionName.isBlank()) ? DEFAULT_REGION : regionName.trim();
        return Region.of(effective);
    }

    private static AwsCredentialsProvider defaultCredentials() {
        return DefaultCredentialsProvider.builder().build();
    }

    private static ClientOverrideConfiguration overrideConfig(Duration apiCallTimeout, Duration attemptTimeout) {
        return ClientOverrideConfiguration.builder()
                .apiCallTimeout(apiCallTimeout)
                .apiCallAttemptTimeout(attemptTimeout)
                .build();
    }
}
