package io.github.returnaction.fitness.moderation;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.time.Clock;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Запускает очередь проверки и доставку решений. */
@EnableScheduling
@ConfigurationPropertiesScan
@SpringBootApplication
public class ModerationServiceApplication {

    /** Единое время решений и служебных проверок. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Запускает сервис с выбранным профилем. */
    public static void main(String[] args) {
        SpringApplication.run(ModerationServiceApplication.class, args);
    }
}
