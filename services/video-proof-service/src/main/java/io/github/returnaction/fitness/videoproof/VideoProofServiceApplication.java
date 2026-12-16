package io.github.returnaction.fitness.videoproof;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureSettings;
import io.github.returnaction.fitness.videoproof.capture.scheduler.CaptureCleanupProperties;
import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import io.github.returnaction.fitness.videoproof.playback.configuration.ModerationGrpcProperties;
import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.review.configuration.ReviewDeliveryProperties;
import io.github.returnaction.fitness.videoproof.submission.configuration.AuthorizationRecoveryProperties;
import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import io.github.returnaction.fitness.videoproof.upload.configuration.UploadProperties;
import io.github.returnaction.fitness.videoproof.upload.configuration.UploadRecoveryProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableConfigurationProperties({DeviceRegistrationProperties.class, CaptureSettings.class, CaptureCleanupProperties.class,
    AuthorizationRecoveryProperties.class, UploadProperties.class, UploadRecoveryProperties.class, S3Properties.class,
    ProcessingProperties.class, ReviewDeliveryProperties.class, ModerationGrpcProperties.class})
@EnableScheduling
public class VideoProofServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(VideoProofServiceApplication.class, args);
    }
}
