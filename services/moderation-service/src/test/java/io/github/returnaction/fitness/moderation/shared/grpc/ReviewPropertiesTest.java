package io.github.returnaction.fitness.moderation.shared.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.returnaction.fitness.moderation.review.configuration.ReviewDeliveryProperties;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.env.PropertiesPropertySource;

/** Проверяет связывание настроек из YAML с изолированным окружением. */
class ReviewPropertiesTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(Settings.class)
        .withInitializer(context -> {
            YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
            yaml.setResources(new ClassPathResource("application.yaml"));
            context.getEnvironment().getPropertySources()
                .addLast(new PropertiesPropertySource("yaml", yaml.getObject()));
            try {
                context.getEnvironment().getPropertySources()
                    .addLast(new ResourcePropertySource("classpath:test-environment.properties"));
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
        });

    @Test
    void bindsLocalPortsAndAllowsLongAnalysis() {
        runner.run(context -> {
            ReviewProperties settings = context.getBean(ReviewProperties.class);
            assertThat(settings.grpc().port()).isEqualTo(9095);
            assertThat(settings.challengeGrpc().port()).isEqualTo(9093);
            assertThat(settings.videoProofGrpc().port()).isEqualTo(9094);
            assertThat(settings.videoProofGrpc().deadline()).isGreaterThan(Duration.ofMinutes(15));
        });
    }

    @Test
    void rejectsInvalidServerClientAndDeliveryConfiguration() {
        for (String invalid : new String[]{"moderation.grpc.port=0", "moderation.video-proof-grpc.deadline=0s",
                "moderation.challenge-grpc.host=", "moderation.review-delivery.batch-size=0"}) {
            runner.withPropertyValues(invalid).run(context -> assertThat(context).hasFailed());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({ReviewProperties.class, ReviewDeliveryProperties.class})
    static class Settings {
    }
}
