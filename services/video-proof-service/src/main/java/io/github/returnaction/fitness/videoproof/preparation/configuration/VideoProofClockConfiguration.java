package io.github.returnaction.fitness.videoproof.preparation.configuration;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Источник времени для проверки сохранённого срока передачи. */
@Configuration(proxyBeanMethods = false)
public class VideoProofClockConfiguration {

    /** Возвращает системные часы UTC. */
    @Bean
    Clock videoProofClock() {
        return Clock.systemUTC();
    }
}
