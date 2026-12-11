package io.github.returnaction.fitness.challenge;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Запускает Challenge Service и включает планировщик восстановления публикаций.
 */
@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class ChallengeServiceApplication {

    /**
     * Запускает приложение Spring Boot с переданными параметрами.
     */
    public static void main(String[] args) {
        SpringApplication.run(ChallengeServiceApplication.class, args);
    }
}
