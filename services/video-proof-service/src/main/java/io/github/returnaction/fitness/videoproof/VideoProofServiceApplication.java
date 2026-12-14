package io.github.returnaction.fitness.videoproof;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureSettings;
import io.github.returnaction.fitness.videoproof.capture.scheduler.CaptureCleanupProperties;
import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableConfigurationProperties({DeviceRegistrationProperties.class, CaptureSettings.class, CaptureCleanupProperties.class})
@EnableScheduling
public class VideoProofServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(VideoProofServiceApplication.class, args);
    }
}
