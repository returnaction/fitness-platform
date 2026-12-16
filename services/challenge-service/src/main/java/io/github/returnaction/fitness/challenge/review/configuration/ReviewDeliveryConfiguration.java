package io.github.returnaction.fitness.challenge.review.configuration;

import io.github.returnaction.fitness.challenge.review.client.ModerationDeliveryClient;
import io.github.returnaction.fitness.challenge.review.repository.ReviewOutboxRepository;
import io.github.returnaction.fitness.challenge.review.scheduler.ReviewDeliveryJob;
import java.io.IOException;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Отделяет длительное ожидание анализа видео от планировщика дедлайнов и возвратов. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "challenge.review-delivery.enabled", matchIfMissing = true)
@EnableConfigurationProperties(ModerationGrpcProperties.class)
public class ReviewDeliveryConfiguration {

    /** Сохраняет последовательное выполнение остальных задач при наличии второго планировщика. */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        return new ThreadPoolTaskScheduler();
    }

    /** Один поток для последовательной доставки допусков в LOCAL. */
    @Bean
    ThreadPoolTaskScheduler reviewDeliveryScheduler() {
        return new ThreadPoolTaskScheduler();
    }

    /** При запуске проверяет возможность загрузить сертификаты клиента. */
    @Bean
    ModerationDeliveryClient moderationDeliveryClient(ModerationGrpcProperties moderationGrpcProperties)
        throws IOException {
        return new ModerationDeliveryClient(moderationGrpcProperties);
    }

    /** Запускает отправку после инициализации клиента и хранилища. */
    @Bean
    ReviewDeliveryJob reviewDeliveryJob(ReviewOutboxRepository reviewOutboxRepo,
                                        ModerationDeliveryClient moderationDeliveryClient,
                                        Clock clock) {
        return new ReviewDeliveryJob(reviewOutboxRepo, moderationDeliveryClient, clock);
    }
}
