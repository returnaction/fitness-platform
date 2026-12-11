package io.github.returnaction.fitness.challenge.start.configuration;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Общие часы сервера Challenge для публикации, вступления и старта турниров. */
@Configuration(proxyBeanMethods = false)
public class ChallengeClockConfiguration {
    @Bean
    Clock challengeClock() {
        return Clock.systemUTC();
    }
}
